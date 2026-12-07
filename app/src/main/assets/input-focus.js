// [BAO_TRI_HYPEROS] Xem 25_BAO_TRI_HYPEROS_ANDROID.md ở gốc source: chẩn đoán theo triệu chứng, API, build và cài đè giữ dữ liệu.
'use strict';
/* [VI] Dùng chung cho mọi ô gõ: chỉ ẩn thanh nổi; không đổi player, tab hoặc nội dung nhập.
 * Android báo IME đóng để xử lý cả trường hợp Back ẩn bàn phím nhưng WebView vẫn giữ focus. */
let appImeVisible=window.musicImeVisible===true;
function isTypingField(el){if(!el||el.disabled||el.readOnly)return false;if(el.isContentEditable)return true;if(el.tagName==='TEXTAREA')return true;if(el.tagName!=='INPUT')return false;return ['text','search','url','email','tel','password','number'].includes(el.type||'text');}
function syncInputChrome(){document.body.classList.toggle('keyboardEditing',appImeVisible||isTypingField(document.activeElement));}
window.onMusicImeVisibility=function(visible){appImeVisible=!!visible;if(!appImeVisible&&isTypingField(document.activeElement))document.activeElement.blur();syncInputChrome();};
document.addEventListener('focusin',syncInputChrome,true);
document.addEventListener('focusout',()=>setTimeout(syncInputChrome,0),true);
window.addEventListener('pageshow',syncInputChrome);
// Bàn phím vật lý không tạo IME: Back đầu tiên kết thúc nhập, Back tiếp theo đi lên cấp cha.
const typingBackInApp=window.backInApp;
window.backInApp=function(){if(isTypingField(document.activeElement)){document.activeElement.blur();syncInputChrome();return;}if(typingBackInApp)return typingBackInApp();};
syncInputChrome();
