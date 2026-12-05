package com.lnxv.player.ui.player

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/** What the YouTube page's `<video>` element currently reports. */
data class WebVideoState(
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedMs: Long = 0L,
    val speed: Float = 1f,
    val isBuffering: Boolean = false,
    val isEnded: Boolean = false
)

/**
 * Lets LNXV's own controls drive YouTube's mobile watch page when direct streams are refused (every Innertube client
 * now answers 403 / LOGIN_REQUIRED without a PO token, but the page itself plays).
 *
 * A small script inside the page reports the `<video>` element's state to [onState] and, once the video is ready,
 * stretches that element over the whole page and hides everything else, so the WebView shows only the picture.
 * The native overlay (play/pause, seek bar, speed, quality, gestures) then calls the commands below, which run
 * JavaScript on the same element. If the page never produces a video (consent wall, sign-in check) [active] stays
 * false and the page remains usable as before.
 */
class YouTubeWebBridge {
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var webView: WebView? = null

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    private val _state = MutableStateFlow(WebVideoState())
    val state: StateFlow<WebVideoState> = _state.asStateFlow()

    /** (available quality names as YouTube spells them, e.g. "hd720"; currently selected one). */
    private val _qualities = MutableStateFlow<Pair<List<String>, String>>(emptyList<String>() to "")
    val qualities: StateFlow<Pair<List<String>, String>> = _qualities.asStateFlow()

    /** (channelId, channelName) read from the watch page itself (ytInitialPlayerResponse.videoDetails). */
    private val _frame = MutableStateFlow<android.graphics.Bitmap?>(null)

    /** A small recent picture of the video, shown under the loading cover while the page reloads or buffers. */
    val frame: StateFlow<android.graphics.Bitmap?> = _frame.asStateFlow()

    private val _aspect = MutableStateFlow(16f / 9f)

    /** Width / height of the picture actually playing (vertical videos are < 1). */
    val aspect: StateFlow<Float> = _aspect.asStateFlow()

    private val _locked = MutableStateFlow<String?>(null)

    /** Quality the user picked from the menu (YouTube's spelling), or null while the page chooses (Auto). */
    val locked: StateFlow<String?> = _locked.asStateFlow()

    private val _storyboard = MutableStateFlow<String?>(null)

    /** Storyboard spec of the playing video (seek-bar preview frames), read from the watch page. */
    val storyboard: StateFlow<String?> = _storyboard.asStateFlow()

    val isPlayingNow: Boolean get() = _active.value && _state.value.isPlaying

    private val _channel = MutableStateFlow<Pair<String, String>?>(null)
    val channel: StateFlow<Pair<String, String>?> = _channel.asStateFlow()

    @Volatile
    private var startAtMs = 0L

    @Volatile
    private var startApplied = false

    @Volatile
    private var savedSpeed: Float? = null

    @Volatile
    private var appContext: android.content.Context? = null

    fun attach(view: WebView) {
        appContext = view.context.applicationContext
        live = this
        webView = view
        view.addJavascriptInterface(this, "LNXVBridge")
    }

    fun detach() {
        if (live === this) live = null
        webView = null
        _active.value = false
    }

    /** New page for a new video / fallback: forget old state, resume at [startAt] once the video is ready. */
    fun reset(startAt: Long) {
        startAtMs = startAt
        startApplied = false
        savedSpeed = null
        _active.value = false
        _state.value = WebVideoState()
        _qualities.value = emptyList<String>() to ""
        _channel.value = null
        _storyboard.value = null
        _locked.value = null
        _frame.value = null
    }

    /**
     * A new document started loading (reload after an error, ad break swapping pages ...). Until the driver reports
     * the video again the page is not "bridged", so the cover comes back instead of the raw YouTube page.
     */
    fun pageStarted() {
        _active.value = false
    }

    /** Injects the reporting script; safe to call on every page load (the script guards itself). */
    fun install() {
        run(DRIVER_JS)
        setFit(fit)
    }

    // window.__lnxvWant = what the user last asked for (true = playing). The page driver uses it to restart the video
    // when YouTube leaves it paused after a seek / buffering, but never against an explicit pause.
    fun play() = run("window.__lnxvWant=true;$GET_P var v=document.querySelector('video');if(p&&p.playVideo)p.playVideo();else if(v)v.play();")

    fun pause() = run("window.__lnxvWant=false;$GET_P var v=document.querySelector('video');if(p&&p.pauseVideo)p.pauseVideo();else if(v)v.pause();")

    fun togglePlay() = run(
        "$GET_P var v=document.querySelector('video');if(v){if(v.paused){window.__lnxvWant=true;if(p&&p.playVideo)p.playVideo();else v.play();}" +
            "else{window.__lnxvWant=false;if(p&&p.pauseVideo)p.pauseVideo();else v.pause();}}"
    )

    fun seekTo(ms: Long) {
        main.removeCallbacks(flushSeek)
        pendingTargetMs = null
        seekToNow(ms)
    }

    private fun seekToNow(ms: Long) {
        val s = (ms.coerceAtLeast(0L) / 1000.0)
        run(
            "window.__lnxvFastUntil=Date.now()+8000;$GET_P if(p&&p.setPlaybackQualityRange)p.setPlaybackQualityRange('tiny','large');" +
                "var v=document.querySelector('video');if(p&&p.seekTo)p.seekTo($s,true);else if(v)v.currentTime=$s;" +
                "if(window.__lnxvWant!==false){if(p&&p.playVideo)p.playVideo();else if(v)v.play();}"
        )
    }

    private var pendingTargetMs: Long? = null
    private val flushSeek = Runnable {
        pendingTargetMs?.let { seekToNow(it) }
        pendingTargetMs = null
    }

    /**
     * Relative seeks (double-tap bursts, +/-10 s buttons) are merged: every tap moves the target, and the page is only
     * asked once, a moment after the last tap. One fetch of the new position instead of one per tap.
     */
    fun seekBy(deltaMs: Long) {
        val dur = _state.value.durationMs
        val base = pendingTargetMs ?: _state.value.positionMs
        var target = (base + deltaMs).coerceAtLeast(0L)
        if (dur > 0L) target = target.coerceAtMost(dur)
        pendingTargetMs = target
        main.removeCallbacks(flushSeek)
        main.postDelayed(flushSeek, 220L)
    }

    fun setSpeed(speed: Float) {
        val r = speed.coerceIn(0.25f, 4f)
        run("$GET_P var v=document.querySelector('video');if(p&&p.setPlaybackRate)p.setPlaybackRate($r);if(v)v.playbackRate=$r;")
    }

    fun startSpeedPreview(speed: Float) {
        if (savedSpeed == null) {
            savedSpeed = _state.value.speed
            setSpeed(speed)
        }
    }

    fun stopSpeedPreview() {
        savedSpeed?.let { setSpeed(it) }
        savedSpeed = null
    }

    @Volatile
    private var fit = "contain"

    /** Mirrors the player's aspect mode on the page's video: "contain" (fit), "cover" (fill/zoom) or "fill" (stretch). */
    fun setFit(value: String) {
        fit = if (value == "cover" || value == "fill") value else "contain"
        run("document.documentElement.style.setProperty('--lnxv-fit','$fit');")
    }

    /** [name] is YouTube's own spelling ("hd1080", "large", ...); anything else is ignored. */
    fun setQuality(name: String) {
        if (!name.matches(Regex("[a-z0-9]{3,12}"))) return
        if (name == "auto") {
            appContext?.let { com.lnxv.player.core.youtube.YouTubePrefs.setSavedQuality(it, null) }
            run("window.__lnxvLock=null;")
            _locked.value = null
            run("$GET_P if(p&&p.setPlaybackQualityRange){p.setPlaybackQualityRange('tiny','highres');}")
            return
        }
        _locked.value = name
        run("window.__lnxvLock='$name';")
        appContext?.let { com.lnxv.player.core.youtube.YouTubePrefs.setSavedQuality(it, name) }
        run(
            "$GET_P " +
                "if(p&&p.setPlaybackQualityRange){p.setPlaybackQualityRange('$name','$name');}" +
                "if(p&&p.setPlaybackQuality){p.setPlaybackQuality('$name');}"
        )
    }

    @JavascriptInterface
    fun onState(json: String) {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return
        val applied = o.optBoolean("a")
        if (applied && !startApplied) {
            startApplied = true
            if (startAtMs > 2000L) seekTo(startAtMs)
            setFit(fit)
            // The quality picked last time (not "Auto") is applied again to this video.
            appContext?.let { c -> com.lnxv.player.core.youtube.YouTubePrefs.savedQuality(c)?.let { setQuality(it) } }
        }
        _state.value = WebVideoState(
            isPlaying = o.optBoolean("p"),
            positionMs = o.optLong("t"),
            durationMs = o.optLong("d"),
            bufferedMs = o.optLong("b"),
            speed = o.optDouble("r", 1.0).toFloat(),
            isBuffering = o.optBoolean("w") || o.optBoolean("x"),
            isEnded = o.optBoolean("e")
        )
        val vw = o.optDouble("vw", 0.0)
        val vh = o.optDouble("vh", 0.0)
        if (vw > 0 && vh > 0) _aspect.value = (vw / vh).toFloat().coerceIn(0.3f, 3.5f)
        if (applied != _active.value) _active.value = applied
    }

    @JavascriptInterface
    fun onFrame(dataUrl: String) {
        runCatching {
            val bytes = android.util.Base64.decode(dataUrl.substringAfter(','), android.util.Base64.DEFAULT)
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { _frame.value = it }
        }
    }

    @JavascriptInterface
    fun onStoryboard(spec: String) {
        if (spec.isNotBlank()) _storyboard.value = spec
    }

    @JavascriptInterface
    fun onChannel(id: String, name: String) {
        if (id.startsWith("UC")) _channel.value = id to name
    }

    @JavascriptInterface
    fun onQualities(json: String) {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return
        val arr = o.optJSONArray("l") ?: return
        val levels = (0 until arr.length()).map { arr.optString(it) }.filter { heightOf(it) != null }
        _qualities.value = levels to o.optString("c")
    }

    private fun run(js: String) {
        main.post { webView?.evaluateJavascript("(function(){$js})();", null) }
    }

    companion object {
        /** The bridge whose page is on screen right now (for PiP / background-audio decisions in the activity). */
        @Volatile
        var live: YouTubeWebBridge? = null

        /** Height in pixels for YouTube's quality names; null for names that are not a fixed resolution. */
        fun heightOf(name: String): Int? = when (name) {
            "highres" -> 4320
            "hd2880" -> 2880
            "hd2160" -> 2160
            "hd1440" -> 1440
            "hd1080" -> 1080
            "hd720" -> 720
            "large" -> 480
            "medium" -> 360
            "small" -> 240
            "tiny" -> 144
            else -> null
        }

        /** JS prelude: `p` = YouTube's player object (its internal API is what the page's own buttons call). */
        private const val GET_P =
            "var p=document.getElementById('movie_player')||document.querySelector('.html5-video-player');"

        private val DRIVER_JS = """
            if(window.__lnxv)return;window.__lnxv=1;
            // Keep playing when the app goes to the background: tell the page it is always visible.
            try{Object.defineProperty(document,'hidden',{configurable:true,get:function(){return false;}});
              Object.defineProperty(document,'webkitHidden',{configurable:true,get:function(){return false;}});
              Object.defineProperty(document,'visibilityState',{configurable:true,get:function(){return 'visible';}});}catch(x){}
            ['visibilitychange','webkitvisibilitychange'].forEach(function(t){
              window.addEventListener(t,function(e){e.stopImmediatePropagation();},true);});
            var applied=false,n=0,sbSent=false,inAd=false,savedRate=1,savedMuted=false,stuckSince=0,pausedSince=0;
            // Recovery: the player shows an error, or buffers for a long time without moving. Reload the same video at
            // the current position (at most once per 20 s so a bad network cannot cause a reload loop).
            function recover(el){
              try{
                var last=+sessionStorage.getItem('lnxvRec')||0;
                if(Date.now()-last<20000)return;
                sessionStorage.setItem('lnxvRec',''+Date.now());
                var vid=new URLSearchParams(location.search).get('v');
                if(vid)location.href='https://www.youtube.com/watch?v='+vid+'&t='+Math.max(0,Math.floor(el.currentTime))+'s';
              }catch(x){}
            }
            function V(){return document.querySelector('video');}
            function layout(el){
              if(!document.getElementById('lnxv-style')){
                var s=document.createElement('style');s.id='lnxv-style';
                s.textContent='html,body{background:#000!important;overflow:hidden!important}'+
                  'body{visibility:hidden!important}'+
                  'video{visibility:visible!important;position:fixed!important;top:0!important;left:0!important;'+
                  'width:100vw!important;height:100vh!important;max-width:none!important;max-height:none!important;'+
                  'object-fit:var(--lnxv-fit,contain)!important;z-index:2147483647!important;background:#000!important;'+
                  'transform:none!important}';
                (document.head||document.documentElement).appendChild(s);
              }
              for(var e=el.parentElement;e&&e!==document.documentElement;e=e.parentElement){
                var st=e.style;
                st.setProperty('transform','none','important');st.setProperty('contain','none','important');
                st.setProperty('filter','none','important');st.setProperty('will-change','auto','important');
                st.setProperty('overflow','visible','important');st.setProperty('clip-path','none','important');
              }
            }
            var chSent=false;
            setInterval(function(){
              if(!chSent){try{var vd=(window.ytInitialPlayerResponse||{}).videoDetails;
                if(vd&&vd.channelId){chSent=true;LNXVBridge.onChannel(vd.channelId,vd.author||'');}}catch(x){}}
              // If YouTube still shows its "allow ads" wall, press its button so playback is not held back.
              if(n%8==0){try{var bs=document.querySelectorAll('button,a,yt-button-shape,tp-yt-paper-button');
                for(var bi=0;bi<bs.length;bi++){var tx=(bs[bi].innerText||bs[bi].textContent||'').trim().toLowerCase();
                  if(tx==='allow youtube ads'){bs[bi].click();break;}}}catch(x){}}
              if(!sbSent){try{var sb=((window.ytInitialPlayerResponse||{}).storyboards||{}).playerStoryboardSpecRenderer;
                if(sb&&sb.spec){sbSent=true;LNXVBridge.onStoryboard(sb.spec);}}catch(x){}}
              var el=V();if(!el)return;
              // An ad that still got through (server-stitched ads): press Skip and run the ad to its end at once.
              var pl=document.getElementById('movie_player')||document.querySelector('.html5-video-player');
              var ad=!!(pl&&pl.classList&&(pl.classList.contains('ad-showing')||pl.classList.contains('ad-interrupting')));
              if(ad){
                if(!inAd){inAd=true;savedRate=el.playbackRate||1;savedMuted=el.muted;}
                try{var sk=document.querySelector('.ytp-skip-ad-button,.ytp-ad-skip-button,.ytp-ad-skip-button-modern');
                  if(sk)(sk.closest('button')||sk).click();}catch(x){}
                try{el.muted=true;el.playbackRate=16;
                  if(isFinite(el.duration)&&el.duration>0&&el.currentTime<el.duration-0.2)el.currentTime=el.duration-0.1;}catch(x){}
              }else if(inAd){
                inAd=false;try{el.playbackRate=savedRate;el.muted=savedMuted;}catch(x){}
              }
              // Buffering finished but the video stayed paused (YouTube does this after a seek): start it again,
              // unless the user paused it or it has ended.
              if(applied&&!inAd&&window.__lnxvWant!==false&&el.paused&&!el.ended&&el.readyState>=3&&n%4==0){
                try{var rp=document.getElementById('movie_player')||document.querySelector('.html5-video-player');
                  if(rp&&rp.playVideo)rp.playVideo();else el.play();}catch(x){}
              }
              if(applied&&!inAd){
                var er=document.querySelector('.ytp-error');
                if(er&&er.offsetParent!==null&&n%4==0)recover(el);
                if(!el.paused&&el.readyState<3){
                  if(!stuckSince)stuckSince=Date.now();
                  else if(Date.now()-stuckSince>15000){stuckSince=Date.now();recover(el);}
                }else stuckSince=0;
              }
              // Paused for more than ~3 s although nobody asked for it (any buffer state): press play again.
              if(applied&&!inAd&&window.__lnxvWant!==false&&el.paused&&!el.ended){
                if(!pausedSince)pausedSince=Date.now();
                else if(Date.now()-pausedSince>3000){
                  pausedSince=Date.now();
                  try{var pp2=document.getElementById('movie_player')||document.querySelector('.html5-video-player');
                    if(pp2&&pp2.playVideo)pp2.playVideo();else el.play();}catch(x){}
                }
              }else pausedSince=0;
              // Every few seconds keep a tiny snapshot of the picture: it is shown under the spinner if the page reloads.
              if(applied&&!inAd&&!el.paused&&el.readyState>=3&&n%16==0){
                try{var vw0=el.videoWidth,vh0=el.videoHeight;
                  if(vw0>0&&vh0>0){var cv=document.createElement('canvas');cv.width=320;cv.height=Math.round(320*vh0/vw0);
                    cv.getContext('2d').drawImage(el,0,0,cv.width,cv.height);
                    LNXVBridge.onFrame(cv.toDataURL('image/jpeg',0.6));}}catch(x){}
              }
              var d=el.duration,fin=isFinite(d)&&d>0;
              if(!applied&&el.readyState>=1&&fin){applied=true;}
              // YouTube starts autoplay muted and keeps its own mute flag: clear both, for the first few seconds.
              if(applied&&n<40){try{var pp=document.getElementById('movie_player')||document.querySelector('.html5-video-player');
                if(pp){if(pp.isMuted&&pp.isMuted()&&pp.unMute)pp.unMute();
                  if(pp.getVolume&&pp.setVolume&&pp.getVolume()<100)pp.setVolume(100);}}catch(x){}
                el.muted=false;if(el.volume<1)el.volume=1;}
              if(applied&&n%4==0)layout(el);
              var b=0;try{if(el.buffered.length)b=el.buffered.end(el.buffered.length-1);}catch(x){}
              // After a seek the picture is first fetched at a low quality (starts fast); the chosen quality comes back
              // once a few seconds are buffered (or after 8 s).
              if(window.__lnxvFastUntil&&(b-el.currentTime>=6||Date.now()>window.__lnxvFastUntil)){
                window.__lnxvFastUntil=0;
                try{var fp=document.getElementById('movie_player')||document.querySelector('.html5-video-player');
                  if(fp&&fp.setPlaybackQualityRange){var lk=window.__lnxvLock;
                    if(lk)fp.setPlaybackQualityRange(lk,lk);else fp.setPlaybackQualityRange('tiny','highres');}}catch(x){}
              }
              try{LNXVBridge.onState(JSON.stringify({a:applied,p:!el.paused&&!el.ended,
                t:Math.round(el.currentTime*1000),d:fin?Math.round(d*1000):0,b:Math.round(b*1000),
                r:el.playbackRate,w:(el.readyState<3&&!el.paused),e:el.ended,x:inAd,vw:el.videoWidth,vh:el.videoHeight}));}catch(x){}
              if(n%8==0){var p=document.getElementById('movie_player')||document.querySelector('.html5-video-player');
                if(p&&p.getAvailableQualityLevels){try{LNXVBridge.onQualities(JSON.stringify(
                  {l:p.getAvailableQualityLevels(),c:p.getPlaybackQuality()}));}catch(x){}}}
              n++;
            },250);
        """.trimIndent()
    }
}
