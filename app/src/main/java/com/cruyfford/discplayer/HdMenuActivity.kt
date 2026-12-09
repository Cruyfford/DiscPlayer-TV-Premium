package com.cruyfford.discplayer

import android.app.Activity
import android.content.Intent
import android.graphics.*
import android.media.MediaPlayer
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.VideoView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import kotlin.math.*

/** USB HD v1, no network or external paths. The authored menu image retains the editor layout. */
class HdMenuActivity : Activity() {
    companion object {
        fun manifest(dir: File): JSONObject? = runCatching {
            if (!dir.isDirectory || dir.isHidden) return null
            val root = dir.canonicalFile
            val file = File(root,"menu.json").canonicalFile
            if (file.parentFile != root || !file.isFile || file.length() !in 1L..2097152L) return null
            JSONObject(file.readText(Charsets.UTF_8)).takeIf {
                it.optString("format") == "USB_MENU_HD" && it.optInt("version") == 1 &&
                (it.optJSONArray("pages")?.length() ?: 0) > 0 &&
                (it.optJSONArray("episodes")?.length() ?: 0) > 0
            }
        }.getOrNull()
        fun isMenu(dir: File) = manifest(dir) != null
        fun cover(dir: File, data: JSONObject): File? = runCatching {
            val root = dir.canonicalFile
            val candidates = listOf(data.optString("cover"), "cover.jpg", "cover.png", "cover.webp",
                data.optJSONArray("pages")?.optJSONObject(0)?.optString("image").orEmpty())
            candidates.firstNotNullOfOrNull { path ->
                if (path.isBlank() || File(path).isAbsolute) null else {
                    val file = File(root,path).canonicalFile
                    file.takeIf { it.path.startsWith(root.path + File.separator) && it.isFile &&
                        it.length() in 1L..8388608L && it.extension.lowercase() in setOf("png","jpg","jpeg","webp") }
                }
            }
        }.getOrNull()
    }
    private lateinit var root: File
    private lateinit var data: JSONObject
    private lateinit var stage: FrameLayout
    private lateinit var menu: MenuView
    private var video: VideoView? = null
    private var music: MediaPlayer? = null
    private var motion: File? = null
    private var song: File? = null
    private var gif: Movie? = null
    private var page = 0
    private var selected = 0
    private var bitmap: Bitmap? = null
    private var pages = listOf<JSONObject>()
    private var episodes = listOf<File>()
    private var stack = mutableListOf<Int>()
    private var highlight = Color.YELLOW
    private var effect = "none"
    private var sounds = false
    private var tone: android.media.ToneGenerator? = null
    private fun file(path: String): File {
        require(path.isNotBlank() && !File(path).isAbsolute)
        val f=File(root,path).canonicalFile
        require(f.path.startsWith(root.path+File.separator) && f.isFile) { "Invalid USB menu file" }
        return f
    }
    private fun optional(key: String): File? = data.optJSONObject("media")?.optString(key)?.takeIf { it.isNotBlank() }?.let { file(it) }
    private fun buttons(): List<JSONObject> {
        val a=pages[page].getJSONArray("buttons")
        return (0 until a.length()).map { a.getJSONObject(it) }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.fullscreen(window)
        try {
            root=File(intent.getStringExtra("root") ?: error("Missing menu")).canonicalFile
            val manifest=file("menu.json");require(manifest.length()<=2*1024*1024)
            data=JSONObject(manifest.readText(Charsets.UTF_8))
            require(data.getString("format")=="USB_MENU_HD" && data.getInt("version")==1)
            require(data.getInt("width")==960 && data.getInt("height")==540)
            val pa=data.getJSONArray("pages");require(pa.length() in 1..100)
            pages=(0 until pa.length()).map { pa.getJSONObject(it) }
            val ep=data.getJSONArray("episodes");require(ep.length() in 1..99)
            episodes=(0 until ep.length()).map { file(ep.getJSONObject(it).getString("file")) }
            require(episodes.all { FileBrowserActivity.kind(it)=="video" })
            for(p in pages){
                file(p.getString("image"))
                val a=p.getJSONArray("buttons");require(a.length()<=100)
                for(i in 0 until a.length()){
                    val b=a.getJSONObject(i);val x=b.getInt("x");val y=b.getInt("y");val w=b.getInt("w");val h=b.getInt("h")
                    require(x in 0..959 && y in 0..539 && w in 1..960-x && h in 1..540-y)
                    val act=b.getString("action")
                    require(act=="all" || (act.startsWith("menu:") && (act.substringAfter(":").toIntOrNull() ?: 0) in 1..pages.size) || (act.startsWith("episode:") && (act.substringAfter(":").toIntOrNull() ?: 0) in 1..episodes.size))
                }
            }
            highlight=runCatching { Color.parseColor(data.optString("highlight","#ffd62d")) }.getOrDefault(Color.YELLOW)
            effect=data.optString("effect","none");sounds=data.optBoolean("button_sound",false)
            if(sounds)tone=runCatching { android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC,25) }.getOrNull()
            motion=optional("motion");song=optional("music")
            stage=FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
            if(motion?.extension?.lowercase()=="gif"){
                gif=Movie.decodeFile(motion!!.path)
            } else if(motion!=null){
                video=VideoView(this).apply {
                    setVideoPath(motion!!.path)
                    setOnPreparedListener { it.isLooping=true;it.setVolume(0f,0f);start() }
                    setOnErrorListener { _,_,_-> Toast.makeText(this@HdMenuActivity,"USB HD: background video unavailable",Toast.LENGTH_SHORT).show();true }
                }
                stage.addView(video,FrameLayout.LayoutParams(1,1,Gravity.CENTER))
            }
            menu=MenuView();stage.addView(menu,FrameLayout.LayoutParams(-1,-1))
            stage.addOnLayoutChangeListener { _,l,t,r,b,_,_,_,_->
                val w=min(r-l,((b-t)*16f/9).toInt());val h=(w*9f/16).toInt()
                video?.let { v-> if(w>0 && h>0 && (v.layoutParams.width!=w || v.layoutParams.height!=h))v.layoutParams=FrameLayout.LayoutParams(w,h,Gravity.CENTER) }
            }
            setContentView(stage);showPage(0);menu.requestFocus()
            if(savedInstanceState==null)optional("intro")?.let { play(listOf(it),false) }
        }catch(e:Exception){Toast.makeText(this,"USB HD: "+(e.message?:"invalid menu"),Toast.LENGTH_LONG).show();finish()}
    }
    private fun showPage(n:Int){
        page=n;selected=0
        val src=file(pages[n].getString("image"))
        val options=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeFile(src.path,options)
        require(options.outWidth in 1..3840 && options.outHeight in 1..2160)
        val next=BitmapFactory.decodeFile(src.path) ?: error("Menu image could not be decoded")
        bitmap?.recycle();bitmap=next;menu.invalidate()
    }
    override fun onResume(){
        super.onResume()
        if(!::menu.isInitialized)return
        video?.start()
        if(song!=null && music==null)music=runCatching {
            MediaPlayer().apply { setDataSource(song!!.path);isLooping=true;prepare();start() }
        }.getOrNull()
        menu.requestFocus();menu.invalidate()
    }
    override fun onPause(){
        video?.pause();music?.release();music=null;super.onPause()
    }
    override fun onDestroy(){
        video?.stopPlayback();music?.release();tone?.release();bitmap?.recycle();super.onDestroy()
    }
    private fun play(files:List<File>,all:Boolean){
        if(files.isEmpty())return
        startActivity(Intent(this,PlayerActivity::class.java)
            .putExtra(PlayerActivity.EXTRA_PATH,files[0].path)
            .putExtra(PlayerActivity.EXTRA_PLAYLIST,files.map{it.path}.toTypedArray())
            .putExtra(PlayerActivity.EXTRA_FORCE_NEXT,all))
    }
    private fun activate(){
        val b=buttons().getOrNull(selected) ?: return
        if(sounds)tone?.startTone(android.media.ToneGenerator.TONE_PROP_ACK,80)
        val a=b.getString("action")
        when {
            a=="all" -> play(episodes,true)
            a.startsWith("episode:") -> play(listOf(episodes[a.substringAfter(":").toInt()-1]),false)
            a.startsWith("menu:") -> { val n=a.substringAfter(":").toInt()-1;if(n!=page){if(n==0)stack.clear() else stack.add(page);showPage(n)} }
        }
    }
    private fun move(dx:Int,dy:Int){
        val bs=buttons();if(bs.isEmpty())return
        val cur=bs[selected]
        fun cx(b:JSONObject)=b.getDouble("x")+b.getDouble("w")/2
        fun cy(b:JSONObject)=b.getDouble("y")+b.getDouble("h")/2
        val nx=cx(cur);val ny=cy(cur)
        val next=bs.indices.filter { it!=selected }.mapNotNull { i->
            val x=cx(bs[i])-nx;val y=cy(bs[i])-ny;val along=x*dx+y*dy
            if(along<=0)null else i to (along+abs(x*dy-y*dx)*2.5)
        }.minByOrNull{it.second}?.first ?: selected
        if(next!=selected){selected=next;if(sounds)tone?.startTone(android.media.ToneGenerator.TONE_PROP_BEEP,40);menu.invalidate()}
    }
    override fun dispatchKeyEvent(e:KeyEvent):Boolean{
        if(!::menu.isInitialized)return super.dispatchKeyEvent(e)
        if(e.keyCode==KeyEvent.KEYCODE_BACK){
            if(e.action==KeyEvent.ACTION_UP){if(stack.isNotEmpty())showPage(stack.removeAt(stack.lastIndex)) else if(page!=0)showPage(0) else finish()};return true
        }
        if(e.action==KeyEvent.ACTION_DOWN)when(e.keyCode){
            KeyEvent.KEYCODE_DPAD_LEFT->{move(-1,0);return true}
            KeyEvent.KEYCODE_DPAD_RIGHT->{move(1,0);return true}
            KeyEvent.KEYCODE_DPAD_UP->{move(0,-1);return true}
            KeyEvent.KEYCODE_DPAD_DOWN->{move(0,1);return true}
            KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER->{if(e.repeatCount==0)activate();return true}
        }
        return super.dispatchKeyEvent(e)
    }
    inner class MenuView:View(this@HdMenuActivity){
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        init{isFocusable=true;isFocusableInTouchMode=true;setLayerType(View.LAYER_TYPE_SOFTWARE,null)}
        override fun onDraw(c:Canvas){
            super.onDraw(c)
            val s=min(width/960f,height/540f);val x=(width-960*s)/2;val y=(height-540*s)/2
            c.save();c.translate(x,y);c.scale(s,s);c.clipRect(0f,0f,960f,540f)
            gif?.let { g-> if(g.width()>0 && g.height()>0){g.setTime((SystemClock.uptimeMillis()%max(1,g.duration()).toLong()).toInt());c.save();c.scale(960f/g.width(),540f/g.height());g.draw(c,0f,0f);c.restore()} }
            bitmap?.let { c.drawBitmap(it,null,RectF(0f,0f,960f,540f),paint) }
            buttons().getOrNull(selected)?.let { b->
                val bx=b.getInt("x").toFloat();val by=b.getInt("y").toFloat();val bw=b.getInt("w").toFloat();val bh=b.getInt("h").toFloat()
                val rect=RectF(bx,by,bx+bw,by+bh);val pulse=(1+sin(SystemClock.uptimeMillis()/180.0))/2
                paint.style=Paint.Style.STROKE;paint.color=when(effect){"fire"->0xffff641e.toInt();"ice","lightning"->0xff65dbff.toInt();else->highlight}
                paint.strokeWidth=if(effect=="none")4f else (3+3*pulse).toFloat()
                if(effect!="none")paint.setShadowLayer((5+6*pulse).toFloat(),0f,0f,paint.color)
                val outline=b.optJSONArray("outline")
                val path=Path()
                var valid=outline!=null && outline.length() in 3..512
                if(valid && outline!=null){
                    for(i in 0 until outline.length()){
                        val point=outline.optJSONArray(i)
                        val px=point?.optDouble(0,Double.NaN)?.toFloat() ?: Float.NaN
                        val py=point?.optDouble(1,Double.NaN)?.toFloat() ?: Float.NaN
                        if(!px.isFinite() || !py.isFinite() || px !in -100f..1060f || py !in -100f..640f){valid=false;break}
                        if(i==0)path.moveTo(px,py) else path.lineTo(px,py)
                    }
                    path.close()
                }
                if(valid)c.drawPath(path,paint)
                else when(b.optString("shape")){
                    "circle" -> c.drawOval(rect,paint)
                    "pill" -> c.drawRoundRect(rect,bh/2,bh/2,paint)
                    "rounded" -> {val radius=min(bw,bh)*0.28f;c.drawRoundRect(rect,radius,radius,paint)}
                    "diamond" -> {path.reset();path.moveTo(rect.centerX(),by);path.lineTo(bx+bw,rect.centerY());path.lineTo(rect.centerX(),by+bh);path.lineTo(bx,rect.centerY());path.close();c.drawPath(path,paint)}
                    else -> {val radius=b.optDouble("radius",8.0).toFloat().coerceIn(0f,min(bw,bh)/2);c.drawRoundRect(rect,radius,radius,paint)}
                }
                paint.clearShadowLayer();paint.style=Paint.Style.FILL;paint.color=Color.WHITE
            }
            c.restore()
            if(gif!=null || effect!="none")postInvalidateDelayed(40)
        }
    }
}
