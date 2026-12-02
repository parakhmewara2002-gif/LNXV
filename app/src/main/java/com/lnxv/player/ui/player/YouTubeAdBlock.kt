package com.lnxv.player.ui.player

import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Keeps ads out of the YouTube page that LNXV plays in its own player.
 *
 * YouTube's player is told which ads to show by `adPlacements` / `playerAds` / `adSlots` inside its player
 * response. A script that runs before the page's own scripts empties those lists wherever the response is parsed
 * (initial page data, `fetch().json()`, `JSON.parse`), so the ad breaks never get scheduled. Ads the server stitches
 * into the video itself cannot be removed this way; the page driver skips those (see YouTubeWebBridge).
 *
 * This works against YouTube's terms of service and can stop working whenever YouTube changes its player.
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
(function(){
  if(window.__lnxvAd)return;window.__lnxvAd=1;
  function scrub(o){
    try{
      if(o&&typeof o==='object'){
        if(o.adPlacements)o.adPlacements=[];
        if(o.playerAds)o.playerAds=[];
        if(o.adSlots)o.adSlots=[];
        if(o.adBreakHeartbeatParams)delete o.adBreakHeartbeatParams;
        if(o.playerResponse)scrub(o.playerResponse);
      }
    }catch(e){}
    return o;
  }
  try{var _p=JSON.parse;JSON.parse=function(){return scrub(_p.apply(this,arguments));};}catch(e){}
  try{var _j=Response.prototype.json;Response.prototype.json=function(){return _j.apply(this,arguments).then(scrub);};}catch(e){}
  try{var v;Object.defineProperty(window,'ytInitialPlayerResponse',{configurable:true,get:function(){return v;},set:function(x){v=scrub(x);}});}catch(e){}
})();
"""
}
