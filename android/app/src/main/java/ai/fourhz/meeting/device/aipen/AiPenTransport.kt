package ai.fourhz.meeting.device.aipen

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic as Characteristic
import android.bluetooth.BluetoothGattDescriptor as Descriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * AI PEN 的 GATT 传输：建立连接、订阅两组服务、串行收发命令、把列表/音频数据包分流给接收方。
 * 不含业务逻辑。每次连接新建一个实例，独享回调和队列；所有 GATT 操作在主线程依次提交，
 * 写入完成与设备业务应答分别等待。
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
internal class AiPenTransport(
    private val listener: Listener,
    private val log: FrameLog,
) : BluetoothGattCallback() {
    interface Listener {
        /** 设备主动上报或应答里带的录音状态。 */
        fun onStatus(status: PenStatus)
        /** 链路断开；[code] 是系统断开码（8 = 链路超时，设备休眠或离开范围）。 */
        fun onDisconnected(code: Int)
        /** 录音中设备约每秒 11 次推送的电平（0..1）。 */
        fun onLevel(level: Float) {}
    }

    /** 最近一次收到任何通知的时刻（elapsedRealtime 毫秒），看门狗据此判断是否需要查询。 */
    @Volatile var lastActivity = android.os.SystemClock.elapsedRealtime()
        private set

    // 业务应答只有一个等待槽，命令必须串行；传输期间整段持有锁，心跳查询让路。
    private val lock = Mutex()
    val idle get() = !lock.isLocked
    private var gatt: BluetoothGatt? = null
    private val connected = CompletableDeferred<Unit>()
    private val discovered = CompletableDeferred<Int>()
    private val negotiated = CompletableDeferred<Int>()
    private var descriptorWrite = CompletableDeferred<Int>()
    private var write = CompletableDeferred<Int>()
    private var expected = -1
    private var response = CompletableDeferred<ByteArray>()
    private var stream: Channel<ByteArray>? = null
    private lateinit var primary: Characteristic
    private var secondary: Characteristic? = null
    var mtu = 23
        private set
    val dual get() = secondary != null

    /** [waitForWake] 用系统 autoConnect：背贴休眠不广播时挂起等待，按键唤醒后由系统自动连上，不设连接超时。 */
    suspend fun open(context: Context, device: BluetoothDevice, waitForWake: Boolean = false) {
        gatt = device.connectGatt(context, waitForWake, this@AiPenTransport, BluetoothDevice.TRANSPORT_LE,
            BluetoothDevice.PHY_LE_1M_MASK, Handler(Looper.getMainLooper()))
        if (waitForWake) connected.await() else withTimeout(20000L) { connected.await() }
        withTimeout(20000L) { setup(checkNotNull(gatt)) }
    }

    private suspend fun setup(client: BluetoothGatt) {
        if (client.requestMtu(512)) mtu = negotiated.await()
        check(client.discoverServices() && discovered.await() == BluetoothGatt.GATT_SUCCESS)
        primary = checkNotNull(subscribe(client, 0xfff0))
        secondary = subscribe(client, 0xffe0)
        Log.i(TAG, "ready mtu=$mtu secondary=$dual")
        log.event("ready mtu=$mtu secondary=$dual")
    }

    private suspend fun subscribe(client: BluetoothGatt, id: Int): Characteristic? {
        val service = client.getService(penUuid(id)) ?: return null
        val tx = service.getCharacteristic(penUuid(id + 1)) ?: return null
        val rx = service.getCharacteristic(penUuid(id + 2)) ?: return null
        if (tx.properties and Characteristic.PROPERTY_WRITE_NO_RESPONSE == 0 ||
            rx.properties and Characteristic.PROPERTY_NOTIFY == 0) return null
        val cccd = rx.getDescriptor(penUuid(0x2902)) ?: return null
        if (!client.setCharacteristicNotification(rx, true)) return null
        descriptorWrite = CompletableDeferred()
        val enabled = Descriptor.ENABLE_NOTIFICATION_VALUE
        val sent = if (Build.VERSION.SDK_INT >= 33) client.writeDescriptor(cccd, enabled) == 0
        else {
            cccd.value = enabled
            client.writeDescriptor(cccd)
        }
        return tx.takeIf { sent && descriptorWrite.await() == BluetoothGatt.GATT_SUCCESS }
    }

    private fun channelFor(code: Int) = if (AiPenCodec.onSecondary(code)) secondary ?: primary else primary

    private fun send(code: Int, data: ByteArray): Boolean {
        val client = gatt ?: return false
        val tx = channelFor(code)
        val frame = AiPenCodec.frame(code, data)
        require(frame.size <= mtu - 3)
        log.frame("tx", tx.uuid, frame)
        val type = Characteristic.WRITE_TYPE_NO_RESPONSE
        write = CompletableDeferred()
        Log.d(TAG, "tx ${code.toString(16)} on ${tx.uuid.toString().take(8)}")
        return if (Build.VERSION.SDK_INT >= 33) client.writeCharacteristic(tx, frame, type) == 0
        else {
            tx.writeType = type
            tx.value = frame
            client.writeCharacteristic(tx)
        }
    }

    suspend fun command(code: Int, data: ByteArray = byteArrayOf(), reply: Boolean = true, wait: Long = 2200L): ByteArray? =
        lock.withLock { exchange(code, data, reply, wait) }

    private suspend fun exchange(code: Int, data: ByteArray, reply: Boolean, wait: Long): ByteArray? {
        expected = code
        response = CompletableDeferred()
        try {
            check(send(code, data))
            check(withTimeout(3000L) { write.await() } == BluetoothGatt.GATT_SUCCESS)
            return if (reply) withTimeoutOrNull(wait) { response.await() } else null
        } finally {
            expected = -1
        }
    }

    suspend fun <T> receive(code: Int, data: ByteArray, read: suspend (Channel<ByteArray>) -> T): T = lock.withLock {
        val inbox = Channel<ByteArray>(512)
        stream = inbox
        try {
            exchange(code, data, reply = false, wait = 0)
            read(inbox)
        } finally {
            stream = null
            inbox.cancel()
        }
    }

    fun close(cancel: PenFile? = null) {
        val client = gatt ?: return
        if (cancel != null) runCatching { send(AiPenCodec.Cmd.DOWNLOAD, cancel.request(cancel = true)) }
        gatt = null
        runCatching { client.disconnect() }
        runCatching { client.close() }
    }

    override fun onConnectionStateChange(client: BluetoothGatt, status: Int, newState: Int) {
        if (client !== gatt) return
        Log.d(TAG, "connection status=$status state=$newState")
        log.event("connection status=$status state=$newState")
        if (status != 0 || newState == BluetoothProfile.STATE_DISCONNECTED) listener.onDisconnected(status)
        else if (newState == BluetoothProfile.STATE_CONNECTED) connected.complete(Unit)
    }

    override fun onMtuChanged(client: BluetoothGatt, size: Int, status: Int) {
        negotiated.complete(if (status == 0) size else 23)
    }

    override fun onServicesDiscovered(client: BluetoothGatt, status: Int) {
        discovered.complete(status)
    }

    override fun onDescriptorWrite(client: BluetoothGatt, descriptor: Descriptor, status: Int) {
        descriptorWrite.complete(status)
    }

    override fun onCharacteristicWrite(client: BluetoothGatt, characteristic: Characteristic, status: Int) {
        write.complete(status)
    }

    override fun onCharacteristicChanged(client: BluetoothGatt, characteristic: Characteristic) {
        onCharacteristicChanged(client, characteristic, characteristic.value ?: return)
    }

    override fun onCharacteristicChanged(client: BluetoothGatt, characteristic: Characteristic, value: ByteArray) {
        if (client !== gatt) return
        lastActivity = android.os.SystemClock.elapsedRealtime()
        log.frame("rx", characteristic.uuid, value)
        // 文档规定列表和音频走 FFF2；FFE2 上出现同格式数据包时同样接收，避免固件差异导致丢包。
        if ((characteristic.uuid == penUuid(0xfff2) || characteristic.uuid == penUuid(0xffe2)) &&
            (AiPenCodec.isList(value) || AiPenCodec.isAudio(value))) {
            stream?.let { if (it.trySend(value).isFailure) it.close(IllegalStateException("overflow")) }
            return
        }
        val frame = AiPenCodec.reply(value) ?: return
        if (frame.code == AiPenCodec.Cmd.STATUS) AiPenCodec.status(frame.data)?.let(listener::onStatus)
        if (frame.code == AiPenCodec.Cmd.LEVEL) AiPenCodec.level(frame.data)?.let(listener::onLevel)
        if (frame.code == expected) {
            Log.d(TAG, "rx ${expected.toString(16)} bytes=${frame.data.size}")
            response.complete(frame.data)
        }
    }

    companion object {
        const val TAG = "MeetingDevice"
    }
}
