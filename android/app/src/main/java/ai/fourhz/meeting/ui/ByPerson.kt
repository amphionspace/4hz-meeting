package ai.fourhz.meeting.ui

import ai.fourhz.meeting.R
import ai.fourhz.meeting.i18n.Speakers
import ai.fourhz.meeting.stream.MeetingReducer
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * 「分人」视图：每个说话人的内容单独显示。
 * - 竖屏手机：一人一页，左右滑或点上方名字切换；
 * - 横屏 / 平板（宽度 ≥ 600dp）：一人一栏并排，同时更新，各自跟随最新；
 * - 没认出是谁的话单独成「未确认说话人」一页 / 一栏放最后，一个字都不丢。
 */
class PersonGroup<T>(val id: String, val name: String, val color: Color, val items: List<T>)

const val UNCLAIMED_GROUP = ""

/** 按说话人分组：顺序跟说话人列表一致，没认出是谁的放最后；没发言的人也保留（显示「还没有发言」）。 */
fun <T> groupByPerson(items: List<T>, speakerOf: (T) -> String?, people: List<Triple<String, String, Color>>, unclaimedColor: Color): List<PersonGroup<T>> {
    val ids = people.map { it.first }.toSet()
    val by = items.groupBy { speakerOf(it)?.takeIf { id -> id in ids } ?: UNCLAIMED_GROUP }
    return people.map { (id, name, color) -> PersonGroup(id, name, color, by[id].orEmpty()) } +
        listOfNotNull(by[UNCLAIMED_GROUP]?.let { PersonGroup(UNCLAIMED_GROUP, MeetingReducer.UNASSIGNED, unclaimedColor, it) })
}

@Composable
fun isWideLayout() = LocalConfiguration.current.screenWidthDp >= 600

/** 横屏手机这类高度很矮的屏幕：收起提示文字，把空间留给内容。 */
@Composable
fun isShortLayout() = LocalConfiguration.current.screenHeightDp < 500

/** 「对话 / 分人」切换。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewSwitch(byPerson: Boolean, onChange: (Boolean) -> Unit) {
    SingleChoiceSegmentedButtonRow {
        SegmentedButton(!byPerson, { onChange(false) }, SegmentedButtonDefaults.itemShape(0, 2), icon = {}) { Text(stringResource(R.string.ui_view_conversation)) }
        SegmentedButton(byPerson, { onChange(true) }, SegmentedButtonDefaults.itemShape(1, 2), icon = {}) { Text(stringResource(R.string.ui_view_by_person)) }
    }
}

/** 名字标签：色点 + 名字 + 句数；选中时浅底色。和详情页原来的说话人标签同一个样式。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PersonPill(name: String, color: Color, count: Int, selected: Boolean, onClick: () -> Unit, onLongClick: (() -> Unit)? = null) {
    val moreLabel = stringResource(R.string.ui_more_actions)
    Row(Modifier.height(36.dp).clip(ControlShape)
        .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface)
        .border(1.dp, if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.outlineVariant, ControlShape)
        .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = onLongClick?.let { moreLabel })
        .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(8.dp))
        Text(Speakers.display(name), Modifier.widthIn(max = 120.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
        Spacer(Modifier.width(6.dp))
        Text(pluralStringResource(R.plurals.ui_lines_count, count, count), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 竖屏用的名字行：点了切到这个人那一页。 */
@Composable
fun <T> PersonTabs(groups: List<PersonGroup<T>>, pager: PagerState, onLongClick: ((PersonGroup<T>) -> Unit)? = null) {
    val scope = rememberCoroutineScope()
    val row = rememberLazyListState()
    LaunchedEffect(pager.currentPage) { if (pager.currentPage < groups.size) row.animateScrollToItem(pager.currentPage) }
    LazyRow(Modifier.fillMaxWidth().padding(vertical = 6.dp), state = row, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(groups, key = { _, g -> g.id }) { i, g ->
            PersonPill(g.name, g.color, g.items.size, pager.currentPage == i, { scope.launch { pager.animateScrollToPage(i) } },
                onLongClick?.let { f -> { f(g) } })
        }
    }
}

/**
 * 分人内容区。竖屏是分页（[pager] 由外面创建，名字行和页面共用）；宽屏是并排的栏。
 * [focus] 返回某人列表里要滚到的位置（回放时跟着播放位置走），不需要时返回 null。
 */
@Composable
fun <T> ByPersonContent(
    groups: List<PersonGroup<T>>, pager: PagerState, live: Boolean, modifier: Modifier,
    itemKey: (T) -> Any, tail: (T) -> Any? = { null }, focus: (PersonGroup<T>) -> Int? = { null },
    onHeader: ((PersonGroup<T>) -> Unit)? = null, onHeaderLong: ((PersonGroup<T>) -> Unit)? = null,
    row: @Composable (T) -> Unit,
) {
    if (isWideLayout()) {
        // 一人一栏：放得下就平分宽度，放不下每栏 300dp 横向滚动
        androidx.compose.foundation.layout.BoxWithConstraints(modifier.fillMaxWidth()) {
            val fits = maxWidth / groups.size.coerceAtLeast(1) >= 280.dp
            Row(Modifier.fillMaxSize().then(if (fits) Modifier else Modifier.horizontalScroll(rememberScrollState()))) {
                groups.forEachIndexed { i, g ->
                    if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant))
                    Column((if (fits) Modifier.weight(1f) else Modifier.width(300.dp)).fillMaxHeight()) {
                        ColumnHeader(g, onHeader, onHeaderLong)
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        PersonList(g, live, Modifier.weight(1f), itemKey, tail, focus(g), row)
                    }
                }
            }
        }
    } else HorizontalPager(pager, modifier.fillMaxWidth(), key = { groups.getOrNull(it)?.id ?: it }, beyondViewportPageCount = 1) { page ->
        groups.getOrNull(page)?.let { g -> PersonList(g, live, Modifier.fillMaxSize(), itemKey, tail, focus(g), row) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun <T> ColumnHeader(g: PersonGroup<T>, onClick: ((PersonGroup<T>) -> Unit)?, onLong: ((PersonGroup<T>) -> Unit)?) {
    Row(Modifier.fillMaxWidth().then(if (onClick != null || onLong != null) Modifier.combinedClickable(onClick = { onClick?.invoke(g) }, onLongClick = onLong?.let { { it(g) } }) else Modifier)
        .padding(horizontal = 16.dp, vertical = if (isShortLayout()) 6.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(g.color))
        Spacer(Modifier.width(8.dp))
        Text(Speakers.display(g.name), Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.width(8.dp))
        Text(pluralStringResource(R.plurals.ui_lines_count, g.items.size, g.items.size), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun <T> PersonList(g: PersonGroup<T>, live: Boolean, modifier: Modifier, itemKey: (T) -> Any, tail: (T) -> Any?, focus: Int?, row: @Composable (T) -> Unit) {
    FollowingList(g.items.size, g.items.lastOrNull()?.let(tail), live, focus, modifier, stringResource(if (g.id == UNCLAIMED_GROUP) R.string.ui_no_unclaimed else R.string.ui_no_speech)) {
        for (item in g.items) item(key = itemKey(item)) { row(item) }
    }
}

/**
 * 跟随最新的列表：会中新内容到达自动滚到底；用户上滑后停止跟随，出现「回到最新」。
 * [focus] 不为空时滚到那一项（会后回放跟着播放位置）。
 */
@Composable
fun FollowingList(count: Int, tail: Any?, live: Boolean, focus: Int?, modifier: Modifier, empty: String, content: LazyListScope.() -> Unit) {
    val list = rememberLazyListState()
    var follow by remember { mutableStateOf(true) }
    val atEnd by remember { derivedStateOf { val info = list.layoutInfo; info.visibleItemsInfo.lastOrNull()?.index?.let { it >= info.totalItemsCount - 1 } ?: true } }
    if (live) {
        LaunchedEffect(list.isScrollInProgress, atEnd) { if (list.isScrollInProgress) follow = atEnd else if (atEnd) follow = true }
        LaunchedEffect(count) { if (follow && count > 0) list.animateScrollToItem(count - 1) }
        LaunchedEffect(tail) { if (follow && count > 0 && !list.isScrollInProgress) list.scrollToItem(count - 1) }
        LaunchedEffect(follow) { if (follow && count > 0 && !list.isScrollInProgress) list.animateScrollToItem(count - 1) }
    }
    LaunchedEffect(focus) { if (focus != null && focus in 0 until count) list.animateScrollToItem(focus) }
    Box(modifier) {
        if (count == 0) Text(empty, Modifier.align(Alignment.Center).padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        if (live && !follow && count > 0) SmallFloatingActionButton(onClick = { follow = true }, Modifier.align(Alignment.BottomEnd).padding(16.dp)) { Text(stringResource(R.string.ui_back_to_latest), 
Modifier.padding(horizontal = 12.dp)) }
    }
}
