// [BAO_TRI_HYPEROS] Xem 25_BAO_TRI_HYPEROS_ANDROID.md ở gốc source: chẩn đoán theo triệu chứng, API, build và cài đè giữ dữ liệu.
'use strict';
/* [HƯỚNG DẪN VI] Điều hướng phân cấp dùng chung: popup → chi tiết panel → panel cha → player → tab.
 * Giữ node DOM thật để bảo toàn dữ liệu nhập và onclick, không dùng innerHTML để khôi phục.
 * Thêm màn hình panel mới phải bọc bằng enterPanel(); xem docs/05_DIEU_HUONG_PHAN_CAP.md.
 */
const panelParents=[],dialogParents=[];
let dialogTitle='',navigationRestoring=false,dialogBackdropPress=false;
function captureView(el){return {nodes:Array.from(el.childNodes),className:el.className,scroll:el.scrollTop};}
function restoreView(el,v){el.replaceChildren(...v.nodes);el.className=v.className;el.scrollTop=v.scroll;}
function dismissNavigationDialogs(){
  dialogBackdropPress=false;clearTimeout(dialogCloseTimer);dialogParents.length=0;dialogTitle='';
  const dialog=$('#dialog');dialog.classList.remove('closing');if(dialog.open)dialog.close();
}
function enterPanel(kind,open){
  if(typeof stopSuggestions==='function')stopSuggestions();
  if(typeof cancelPlaylistHold==='function')cancelPlaylistHold();
  if(kind!=='trash'&&typeof resetTrashSelection==='function')resetTrashSelection();
  if(typeof clearToast==='function')clearToast();
  if(typeof clearUndo==='function')clearUndo();
  if(!navigationRestoring){
    dismissNavigationDialogs();
    const el=$('#panel');
    if(el.classList.contains('open')&&panel!==kind){
      panelParents.push({kind:panel,view:captureView(el),lyricsId,lyricsFollow,lyricsKey,lyricActive,lyricsManualUntil,lyricsData,lyricsLines,trimId,trimStart,trimEnd});
    }else if(!el.classList.contains('open'))panelParents.length=0;
  }
  return open();
}
function backPanel(){
  if(panel==='trash'&&typeof resetTrashSelection==='function')resetTrashSelection();
  if(typeof clearToast==='function')clearToast();
  const parent=panelParents.pop(),el=$('#panel');
  if(!parent){el.classList.remove('open','lyricsPanel');panel='';return;}
  panel=parent.kind;
  ({lyricsId,lyricsFollow,lyricsKey,lyricActive,lyricsManualUntil,lyricsData,lyricsLines,trimId,trimStart,trimEnd}=parent);
  restoreView(el,parent.view);
  if(panel==='lyrics'){lyricActive=-2;refreshLyrics();}
  if(panel==='trim')drawWave();
  if(panel==='backups'){backupLast='';pollBackup();}
}
// Bọc mọi nơi mở panel; render lại cùng màn hình không tạo thêm cấp.
const navSettings=settings,navTrash=trashList,navTrim=trim,navLyrics=openLyrics,navPanel=openPanelView;
settings=function(){return enterPanel('settings',()=>navSettings());};
trashList=function(){return enterPanel('trash',()=>navTrash());};
trim=function(t){return enterPanel('trim',()=>navTrim(t));};
openLyrics=function(t,follow){return enterPanel('lyrics',()=>navLyrics(t,follow));};
openPanelView=function(kind,title,body){return enterPanel(kind,()=>navPanel(kind,title,body));};
const navModal=modal;
modal=function(title,body,actions=[]){
  dialogBackdropPress=false;
  clearTimeout(dialogCloseTimer);$('#dialog').classList.remove('closing');
  if($('#dialog').open&&dialogTitle!==title)dialogParents.push({title:dialogTitle,view:captureView($('#dialogContent')),scroll:$('#dialog').scrollTop});
  dialogTitle=title;return navModal(title,body,actions);
};
closeModal=function(){
  dialogBackdropPress=false;
  const dialog=$('#dialog');if(!dialog.open)return;
  clearTimeout(dialogCloseTimer);
  const parent=dialogParents.pop();
  if(parent){dialog.classList.remove('closing');dialogTitle=parent.title;restoreView($('#dialogContent'),parent.view);dialog.scrollTop=parent.scroll;return;}
  dialogTitle='';dialog.classList.add('closing');
  dialogCloseTimer=setTimeout(()=>{dialog.close();dialog.classList.remove('closing');},state.reduce?0:150);
};
const navChangeTab=changeTab;
changeTab=function(t){
  if(typeof stopSuggestions==='function')stopSuggestions();
  if(typeof cancelPlaylistHold==='function')cancelPlaylistHold();
  if(typeof resetTrashSelection==='function')resetTrashSelection();
  if(typeof clearToast==='function')clearToast();
  if(typeof clearUndo==='function')clearUndo();
  dismissNavigationDialogs();panelParents.length=0;panel='';$('#panel').classList.remove('open','lyricsPanel');$('#player').classList.remove('open');
  return navChangeTab(t);
};
window.backInApp=function(){
  if(panel==='trash'&&typeof trashSelecting!=='undefined'&&trashSelecting&&!$('#dialog').open){resetTrashSelection();repaintTrash();return;}
  if(typeof clearToast==='function')clearToast();
  // Đóng một lớp mỗi lần; không nhảy thẳng về Trang chủ từ màn hình chi tiết.
  if($('#dialog').open){if(!$('#dialog').classList.contains('closing'))closeModal();return;}
  if($('#panel').classList.contains('open')){backPanel();return;}
  panelParents.length=0;
  if($('#player').classList.contains('open')){$('#player').classList.remove('open');return;}
  if(selecting){clearSelection();renderMain();return;}
  if(tab!=='home'){changeTab('home');return;}
  safe('background');
};
// Mũi tên và Back Android dùng cùng một quy tắc. Chặn listener gốc đóng thẳng panel.
document.addEventListener('click',e=>{
  const button=e.target.closest('[data-a]');if(!button)return;
  if(['closePanel','closePlayer'].includes(button.dataset.a)||button.dataset.a==='settings'&&panel==='trash'&&button.closest('.sheetTop')){
    e.preventDefault();e.stopImmediatePropagation();window.backInApp();
  }
},true);
$('#dialog').addEventListener('cancel',e=>{e.preventDefault();window.backInApp();});

// [MỤC VI] Chạm nền mờ đóng toàn bộ popup, không thực thi nút xác nhận.
// Chỉ đóng khi cả điểm bắt đầu và click đều ngoài khung; kéo từ nội dung ra ngoài không đóng.
function outsideDialog(e){const r=$('#dialog').getBoundingClientRect();return e.clientX<r.left||e.clientX>r.right||e.clientY<r.top||e.clientY>r.bottom;}
$('#dialog').addEventListener('pointerdown',e=>{dialogBackdropPress=e.isPrimary!==false&&e.button===0&&e.target===$('#dialog')&&outsideDialog(e);});
$('#dialog').addEventListener('pointercancel',()=>dialogBackdropPress=false);
$('#dialog').addEventListener('click',e=>{
  const dismiss=dialogBackdropPress&&e.target===$('#dialog')&&outsideDialog(e);dialogBackdropPress=false;
  if(!dismiss||!$('#dialog').open)return;e.preventDefault();e.stopImmediatePropagation();dialogParents.length=0;closeModal();
});
