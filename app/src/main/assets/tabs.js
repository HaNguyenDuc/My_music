'use strict';
/* [HƯỚNG DẪN VI] Vuốt tab ở trang gốc: trái → tab kế, phải → tab trước.
 * Không bắt vuốt khi đang ở panel/player/popup, chọn nhiều, mép Back hệ thống,
 * thanh tua, ô nhập hoặc danh sách cuộn ngang. Nối với changeTab() của navigation.js.
 */
const rootTabs=['home','library','convert'];let tabSwipe=null,suppressTabClickUntil=0,tabTransition=null;
function tabSwipeDestination(current,dx,dy,duration){
  if(duration>10000||Math.abs(dx)<70||Math.abs(dx)<Math.abs(dy)*1.6)return null;
  const next=rootTabs.indexOf(current)+(dx<0?1:-1);return next>=0&&next<rootTabs.length?rootTabs[next]:null;
}
function canSwipeTabs(target,x,width){
  return !!target.closest('#main,#nav')&&!target.closest('input,textarea,select,a,.clearableField,[contenteditable="true"],.albums,.filters,.historyChips,#ytViewport,#alphaRail,.selectionBar')&&x>24&&x<width-24&&!selecting&&!$('#dialog').open&&!$('#panel').classList.contains('open')&&!$('#player').classList.contains('open');
}
document.addEventListener('pointerdown',e=>{
  if(e.isPrimary===false||e.button>0){tabSwipe=null;window.rootTabGesture=false;return;}
  if(!canSwipeTabs(e.target,e.clientX,window.innerWidth)){tabSwipe=null;window.rootTabGesture=false;return;}
  if(tabTransition){tabTransition.cancel();tabTransition=null;}window.rootTabGesture=true;
  tabSwipe={id:e.pointerId,x:e.clientX,y:e.clientY,time:performance.now(),tab};
},{passive:true});
document.addEventListener('pointermove',e=>{
  if(!tabSwipe||e.pointerId!==tabSwipe.id)return;
  const dx=Math.abs(e.clientX-tabSwipe.x),dy=Math.abs(e.clientY-tabSwipe.y);
  if(dy>12&&dy>dx){tabSwipe=null;window.rootTabGesture=false;} // Đã cuộn dọc thì không đổi thành vuốt tab giữa chừng.
},{passive:true});
document.addEventListener('pointercancel',()=>{tabSwipe=null;window.rootTabGesture=false;},{passive:true});
document.addEventListener('visibilitychange',()=>{if(document.hidden){tabSwipe=null;window.rootTabGesture=false;if(tabTransition){tabTransition.cancel();tabTransition=null;}}});
document.addEventListener('pointerup',e=>{
  const start=tabSwipe;tabSwipe=null;window.rootTabGesture=false;if(!start||e.pointerId!==start.id||tab!==start.tab)return;
  if($('#dialog').open||$('#panel').classList.contains('open')||$('#player').classList.contains('open')||selecting)return;
  const dx=e.clientX-start.x,dy=e.clientY-start.y,destination=tabSwipeDestination(tab,dx,dy,performance.now()-start.time);
  // Cử chỉ ngang rõ ràng không được trở thành một cú bấm bài hát sau khi thả tay.
  if(Math.abs(dx)>=30&&Math.abs(dx)>Math.abs(dy)*1.6)suppressTabClickUntil=performance.now()+350;
  if(!destination)return;
  changeTab(destination);
  if(!state.reduce&&!window.matchMedia('(prefers-reduced-motion: reduce)').matches){
    // Chỉ chuyển opacity: không transform main chứa thanh chữ cái position:fixed.
    if(tabTransition)tabTransition.cancel();
    tabTransition=$('#main').animate([{opacity:.88},{opacity:1}],{duration:120,easing:'ease-out'});
  }
},{passive:true});
document.addEventListener('click',e=>{if(performance.now()<suppressTabClickUntil&&e.target.closest('#main,#nav')){e.preventDefault();e.stopImmediatePropagation();}},true);
