'use strict';
(() => {
  const names={targetColumnsPerRow:'每行最多列数',speakerLimit:'说话人人数上限'};
  for(const select of document.querySelectorAll('select')){
    const group=document.createElement('div');group.className='choice-options';group.setAttribute('role','group');group.setAttribute('aria-label',t(names[select.id]||'选项'));
    select.classList.add('choice-native');select.tabIndex=-1;select.setAttribute('aria-hidden','true');select.after(group);
    let scheduled=false;
    const render=()=>{scheduled=false;const focused=document.activeElement?.dataset?.choiceValue;group.replaceChildren();for(const option of select.options){const button=document.createElement('button');button.type='button';button.className='choice-option';button.dataset.choiceValue=option.value;button.textContent=option.textContent;button.disabled=select.matches(':disabled')||option.disabled;button.setAttribute('aria-pressed',String(option.selected));button.onclick=()=>{if(button.disabled)return;select.value=option.value;select.dispatchEvent(new Event('change',{bubbles:true}));document.dispatchEvent(new CustomEvent('settings-user-choice',{detail:select}));schedule();};group.append(button);if(focused===option.value)button.focus({preventScroll:true});}};
    const schedule=()=>{if(!scheduled){scheduled=true;queueMicrotask(render);}};
    new MutationObserver(schedule).observe(select,{attributes:true,childList:true,subtree:true,characterData:true});
    for(let parent=select.parentElement;parent;parent=parent.parentElement)if(parent.tagName==='FIELDSET')new MutationObserver(schedule).observe(parent,{attributes:true,attributeFilter:['disabled']});
    select.addEventListener('change',schedule);
    render();
  }
})();
