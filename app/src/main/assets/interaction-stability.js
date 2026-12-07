'use strict';
/* [VI] Không dựng lại DOM dưới ngón tay hoặc ô đang gõ khi nền cập nhật. Xem 28_CUON_BAN_PHIM_VA_TAC_VU_NEN.md. */
const interactionPointers=new Set();let interactionQuietUntil=0,interactionRefreshPending=false,interactionTimer=0,rootPaintPending=false,backgroundRefreshDepth=0;
function rootIsTyping(){const el=document.activeElement;return !!el&&$('#main')?.contains(el)&&typeof isTypingField==='function'&&isTypingField(el);}
function scheduleInteractionFlush(){clearTimeout(interactionTimer);interactionTimer=setTimeout(()=>{if(document.hidden||interactionPointers.size)return;const remaining=interactionQuietUntil-performance.now();if(remaining>0){scheduleInteractionFlush();return;}if(interactionRefreshPending){interactionRefreshPending=false;refresh();}if(rootPaintPending&&!rootIsTyping()){rootPaintPending=false;const y=$('#main').scrollTop;renderMain();$('#main').scrollTop=y;}},180);}
const stablePaintRootContent=paintRootContent;
paintRootContent=function(content){if(backgroundRefreshDepth&&paintedRootTab===tab&&rootIsTyping()){rootPaintPending=true;return;}rootPaintPending=false;const positions=[];if(paintedRootTab===tab)document.querySelectorAll('#main #jobs,#main #tracklist,#main .ytViewport,#main .historyList').forEach(el=>positions.push({selector:el.id?'#'+el.id:'.'+(el.classList.contains('ytViewport')?'ytViewport':'historyList'),top:el.scrollTop}));const result=stablePaintRootContent(content);for(const pos of positions){const el=$('#main '+pos.selector);if(el)el.scrollTop=pos.top;}return result;};
const stableRefresh=refresh;
refresh=function(){if(document.hidden||interactionPointers.size||performance.now()<interactionQuietUntil){interactionRefreshPending=true;scheduleInteractionFlush();return;}backgroundRefreshDepth++;try{return stableRefresh();}finally{backgroundRefreshDepth--;}};
document.addEventListener('pointerdown',e=>{if(e.pointerType!=='mouse')interactionPointers.add(e.pointerId);},true);
function finishInteraction(e){if(interactionPointers.delete(e.pointerId)){interactionQuietUntil=performance.now()+180;scheduleInteractionFlush();}}
document.addEventListener('pointerup',finishInteraction,true);document.addEventListener('pointercancel',finishInteraction,true);
document.addEventListener('scroll',e=>{if(e.target===document||e.target?.closest?.('#main,#panel,#upNextList,#dialog')){interactionQuietUntil=performance.now()+180;scheduleInteractionFlush();}},true);
document.addEventListener('focusout',scheduleInteractionFlush,true);
document.addEventListener('visibilitychange',()=>{if(document.hidden){interactionPointers.clear();clearTimeout(interactionTimer);}else{interactionQuietUntil=0;interactionRefreshPending=true;scheduleInteractionFlush();}});
// [VI] Popup có nhiều lựa chọn (playlist, bản lời, tùy chọn bài): cuộn danh sách, giữ nút hành động bên ngoài.
function boundLongMenuLists(){const content=$('#dialogContent');if(!content)return;let run=[];const flush=()=>{if(run.length>=5){const box=document.createElement('div');box.className='pickerViewport';run[0].before(box);box.append(...run);}run=[];};for(const child of [...content.children]){if(child.classList.contains('menuitem'))run.push(child);else flush();}flush();}
const stableModal=modal;
modal=function(...args){const result=stableModal(...args);boundLongMenuLists();return result;};
