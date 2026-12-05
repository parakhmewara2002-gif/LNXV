package com.lnxv.player.ui.player

import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Page scripts that run before YouTube's own (document start).
 *
 * Ads are NOT blocked any more: editing the player response made YouTube show its "Ad blockers are not allowed"
 * wall, which also stops playback. Ads play normally and the page driver (see YouTubeWebBridge) skips them: it
 * presses "Skip", mutes the ad and runs it to its end at once. What remains here is the H.264-only codec switch.
 */
object YouTubeAdBlock {
    /** True when the WebView can run [SCRIPT] before the page's scripts (WebView 98+). */
    @Volatile
    var documentStartSupported: Boolean = false
        private set

    fun install(webView: WebView) {
        documentStartSupported = runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(webView, SCRIPT, setOf("https://www.youtube.com"))
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    const val SCRIPT = """
// Ask for H.264 only (what the "h264ify" extension does). On phones without VP9/AV1 hardware decoding the desktop
// page otherwise picks those codecs: every seek then stalls on a spinner and ends on a black screen.
(function(){
  if(window.__lnxvCodec)return;window.__lnxvCodec=1;
  var bad=/vp0?9|av01|av1/i;
  try{
    var its=MediaSource.isTypeSupported.bind(MediaSource);
    MediaSource.isTypeSupported=function(t){return bad.test(t)?false:its(t);};
  }catch(e){}
  try{
    var vp=HTMLVideoElement.prototype.canPlayType;
    HTMLVideoElement.prototype.canPlayType=function(t){return bad.test(t)?'':vp.call(this,t);};
  }catch(e){}
  try{
    var mc=navigator.mediaCapabilities;
    if(mc&&mc.decodingInfo){
      var di=mc.decodingInfo.bind(mc);
      mc.decodingInfo=function(c){
        var ct=(c&&c.video&&c.video.contentType)||'';
        if(bad.test(ct))return Promise.resolve({supported:false,smooth:false,powerEfficient:false});
        return di(c);
      };
    }
  }catch(e){}
})();
"""
}
