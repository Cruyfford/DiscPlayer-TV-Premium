package com.cruyfford.discplayer

import android.app.Activity
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.storage.StorageManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import java.io.File
import java.util.concurrent.Executors

/** Offline library for authored USB HD menus. Card activation opens the authored menu itself. */
class HdLibraryActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private lateinit var scroll: ScrollView
    private lateinit var refreshButton: View
    private var languageVersion=L.version
    private var cardColumns=3
    private var artHeight=150
    private val executor=Executors.newSingleThreadExecutor()
    private var generation=0
    private var lastCover:String?=null
    private data class Entry(val dir:File,val title:String,val count:Int,val cover:File?)
    private fun dp(v:Int)=Ui.dp(this,v)
    private val receiver=object:BroadcastReceiver(){
        override fun onReceive(c:Context,i:Intent){refresh()}
    }
    private fun gradient(top:Int,bottom:Int,radius:Int=0,border:Int=0,stroke:Int=0)=GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(top,bottom)).apply {
        cornerRadius=dp(radius).toFloat()
        if(stroke>0)setStroke(dp(stroke),border)
    }

    private fun actionChip(icon:String,label:String,primary:Boolean=false,action:()->Unit):View {
        val chip=LinearLayout(this).apply {
            orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER
            isFocusable=true;isClickable=true;contentDescription=label
            setPadding(dp(13),dp(9),dp(13),dp(9));minimumHeight=dp(42)
            background=StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused),gradient(0xFF279AF5.toInt(),0xFF1152B9.toInt(),12,0xFF9BEAFF.toInt(),2))
                addState(intArrayOf(android.R.attr.state_pressed),gradient(0xFF237DCE.toInt(),0xFF164B95.toInt(),12,0xFF9BEAFF.toInt(),2))
                addState(intArrayOf(),if(primary)gradient(0xFF167DC9.toInt(),0xFF104384.toInt(),12,0xFF4C9ADD.toInt(),1)
                    else gradient(0xFF213E5D.toInt(),0xFF10233D.toInt(),12,0xFF42658D.toInt(),1))
            }
            setOnFocusChangeListener{v,focused->
                v.animate().scaleX(if(focused)1.045f else 1f).scaleY(if(focused)1.045f else 1f).setDuration(130).start()
                v.elevation=if(focused)dp(9).toFloat() else 0f
            }
            setOnClickListener{action()}
        }
        chip.addView(Glyph(icon,0xFFE6F5FF.toInt()),LinearLayout.LayoutParams(dp(21),dp(21)).apply{marginEnd=dp(7)})
        chip.addView(Ui.text(this,label,15f,0xFFF1F8FF.toInt(),true).apply{isSingleLine=true})
        return chip
    }

    private inner class Glyph(private val kind:String,private val tint:Int):View(this@HdLibraryActivity) {
        private val p=Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c:Canvas){
            super.onDraw(c);val s=minOf(width,height)/24f
            c.save();c.translate((width-24*s)/2,(height-24*s)/2);c.scale(s,s)
            p.color=tint;p.style=Paint.Style.STROKE;p.strokeWidth=1.8f;p.strokeCap=Paint.Cap.ROUND;p.strokeJoin=Paint.Join.ROUND
            val path=Path()
            when(kind){
                "back"->{c.drawLine(5f,12f,20f,12f,p);path.moveTo(11f,6f);path.lineTo(5f,12f);path.lineTo(11f,18f);c.drawPath(path,p)}
                "refresh"->{c.drawArc(RectF(4f,4f,20f,20f),-70f,275f,false,p);path.moveTo(20f,4f);path.lineTo(20f,11f);path.lineTo(13f,11f);c.drawPath(path,p)}
                "settings"->{c.drawCircle(12f,12f,6f,p);c.drawCircle(12f,12f,2.4f,p);for(i in 0..7){val a=i*Math.PI/4;c.drawLine((12+7*kotlin.math.cos(a)).toFloat(),(12+7*kotlin.math.sin(a)).toFloat(),(12+10*kotlin.math.cos(a)).toFloat(),(12+10*kotlin.math.sin(a)).toFloat(),p)}}
                "folder"->{path.moveTo(3f,7f);path.lineTo(9f,7f);path.lineTo(11f,10f);path.lineTo(21f,10f);path.lineTo(21f,20f);path.lineTo(3f,20f);path.close();c.drawPath(path,p);c.drawLine(3f,13f,21f,13f,p)}
                "usb"->{c.save();c.rotate(38f,12f,12f);c.drawRoundRect(RectF(6f,9f,18f,22f),3f,3f,p);c.drawRect(8f,2f,16f,9f,p);c.drawLine(11f,4f,11f,6f,p);c.drawLine(14f,4f,14f,6f,p);c.restore()}
                "play"->{c.drawCircle(12f,12f,10f,p);p.style=Paint.Style.FILL;path.moveTo(10f,7f);path.lineTo(17f,12f);path.lineTo(10f,17f);path.close();c.drawPath(path,p)}
            }
            c.restore()
        }
    }

    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState);Ui.fullscreen(window)
        val widthDp=resources.displayMetrics.widthPixels/resources.displayMetrics.density
        cardColumns=if(widthDp>=760)3 else if(widthDp>=400)2 else 1
        artHeight=((widthDp-64f-cardColumns*18f)/cardColumns*0.53f).toInt().coerceIn(100,260)
        val column=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL;layoutDirection=L.dir
            background=gradient(0xFF102849.toInt(),0xFF050C1D.toInt())
            setPadding(dp(26),dp(20),dp(26),dp(12));clipChildren=false;clipToPadding=false
        }
        val brand=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        brand.addView(Glyph("usb",0xFFA6E5FF.toInt()).apply{
            background=gradient(0xFF2465AB.toInt(),0xFF0C2B59.toInt(),14,0xFF63CFFF.toInt(),2)
            setPadding(dp(8),dp(8),dp(8),dp(8))
        },LinearLayout.LayoutParams(dp(48),dp(48)).apply{marginEnd=dp(12)})
        val titles=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        titles.addView(Ui.text(this,L.s("مكتبة USB HD","USB HD Library"),if(widthDp>=760)27f else 23f,0xFFF4F8FF.toInt(),true).apply{isSingleLine=true})
        titles.addView(Ui.text(this,L.s("USB HD Library","Your movies & anime"),13f,0xFF9BBCE2.toInt()).apply{isSingleLine=true})
        brand.addView(titles)
        val actions=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;clipChildren=false}
        fun addAction(v:View){actions.addView(v,LinearLayout.LayoutParams(WRAP_CONTENT,WRAP_CONTENT).apply{marginStart=dp(7)})}
        addAction(actionChip("settings",L.s("الإعدادات","Settings"),true){startActivity(Intent(this,SettingsActivity::class.java))})
        refreshButton=actionChip("refresh",L.s("تحديث","Refresh")){refresh()}
        addAction(refreshButton)
        if(!FileBrowserActivity.hasAllFiles())addAction(actionChip("usb",L.s("الصلاحية","Access")){FileBrowserActivity.askAllFiles(this)})
        if(widthDp>=1050){
            val header=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;clipChildren=false}
            header.addView(brand,LinearLayout.LayoutParams(0,WRAP_CONTENT,1f));header.addView(actions)
            column.addView(header)
        }else{
            column.addView(brand)
            val actionScroll=HorizontalScrollView(this).apply{isHorizontalScrollBarEnabled=false;clipChildren=false;clipToPadding=false;addView(actions)}
            column.addView(actionScroll,LinearLayout.LayoutParams(MATCH_PARENT,WRAP_CONTENT).apply{topMargin=dp(8)})
        }
        scroll=ScrollView(this).apply{clipChildren=false;clipToPadding=false;isVerticalScrollBarEnabled=false}
        list=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;clipChildren=false;clipToPadding=false;setPadding(dp(5),dp(8),dp(5),dp(8))}
        scroll.addView(list);column.addView(scroll,LinearLayout.LayoutParams(MATCH_PARENT,0,1f).apply{topMargin=dp(8)})
        status=Ui.text(this,"",13f,0xFFB5D9F3.toInt()).apply{
            background=gradient(0xFF173353.toInt(),0xFF0E213A.toInt(),13,0xFF335879.toInt(),1)
            setPadding(dp(12),dp(7),dp(12),dp(7));maxLines=2
        }
        column.addView(status,LinearLayout.LayoutParams(WRAP_CONTENT,WRAP_CONTENT).apply{gravity=Gravity.END;topMargin=dp(5)})
        setContentView(column)
        if(Build.VERSION.SDK_INT in 23..29 && checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE),42)
        }
    }
    override fun onStart(){
        super.onStart()
        val f=IntentFilter().apply{
            addAction(Intent.ACTION_MEDIA_MOUNTED);addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED);addAction(Intent.ACTION_MEDIA_EJECT);addDataScheme("file")
        }
        if(Build.VERSION.SDK_INT>=33)registerReceiver(receiver,f,Context.RECEIVER_EXPORTED) else registerReceiver(receiver,f)
    }
    override fun onResume(){
        super.onResume()
        if(languageVersion!=L.version){recreate();return}
        refresh()
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray){
        super.onRequestPermissionsResult(requestCode,permissions,grantResults);refresh()
    }
    override fun onStop(){runCatching{unregisterReceiver(receiver)};super.onStop()}
    override fun onDestroy(){generation++;executor.shutdownNow();super.onDestroy()}
    private fun roots():List<File>{
        val out=linkedSetOf<File>()
        if(Build.VERSION.SDK_INT>=24)runCatching{
            for(v in getSystemService(StorageManager::class.java).storageVolumes){
                if(!v.isRemovable || v.state !in listOf(Environment.MEDIA_MOUNTED,Environment.MEDIA_MOUNTED_READ_ONLY))continue
                val d=if(Build.VERSION.SDK_INT>=30)v.directory else runCatching{v.javaClass.getMethod("getPathFile").invoke(v) as File}.getOrNull()
                if(d!=null && d.canRead())out.add(d.canonicalFile)
            }
        }
        File("/storage").listFiles()?.filter{it.isDirectory && it.name !in listOf("self","emulated") && it.canRead()}?.forEach{runCatching{out.add(it.canonicalFile)}}
        return out.toList()
    }
    private fun refresh(){
        if(isFinishing || isDestroyed)return
        val g=++generation
        status.text=L.s("جارٍ البحث عن القوائم…","Scanning USB menus…")
        list.removeAllViews()
        executor.execute{
            val found=ArrayList<Entry>();val seen=HashSet<String>();var visited=0
            fun scan(dir:File,depth:Int,root:File){
                if(Thread.currentThread().isInterrupted || visited>=1500 || found.size>=120 || depth>4)return
                val d=runCatching{dir.canonicalFile}.getOrNull()?:return
                if(d!=root && !d.path.startsWith(root.path+File.separator))return
                if(d.isHidden || !d.canRead() || !seen.add(d.path))return
                visited++
                val m=HdMenuActivity.manifest(d)
                if(m!=null){
                    found.add(Entry(d,m.optString("title").ifBlank{d.name},m.optJSONArray("episodes")?.length()?:0,HdMenuActivity.cover(d,m)));return
                }
                if(depth<4)d.listFiles()?.asSequence()?.filter{it.isDirectory && !it.isHidden && !it.name.equals("VIDEO_TS",true) && !it.name.equals("Android",true)}?.take(500)?.forEach{scan(it,depth+1,root)}
            }
            val drives=runCatching{roots()}.getOrDefault(emptyList())
            runCatching{drives.forEach{scan(it,0,it)}}
            val sorted=found.sortedBy{it.title.lowercase()}
            runOnUiThread{
                if(g!=generation || isDestroyed || isFinishing)return@runOnUiThread
                status.text=if(drives.isEmpty()) L.s("○  لا يوجد USB متصل","○  No USB connected") else L.s("●  USB متصل  •  ${sorted.size} قائمة","●  USB connected  •  ${sorted.size} menus")
                val cols=cardColumns
                if(sorted.isEmpty()){
                    list.addView(Ui.text(this,L.s("لا توجد قوائم USB HD","No USB HD menus"),23f,0xFFE4F2FF.toInt(),true).apply{gravity=Gravity.CENTER;setPadding(0,dp(45),0,dp(8))})
                    list.addView(Ui.text(this,L.s("وصّل الفلاش أو تحقق من صلاحية الملفات، ثم اضغط تحديث.","Connect your USB drive or check file access, then refresh."),16f,Ui.SUB).apply{gravity=Gravity.CENTER;setPadding(dp(12),0,dp(12),dp(20))})
                    refreshButton.requestFocus()
                }
                var first:View?=null;var restore:View?=null
                sorted.chunked(cols).forEach{group->
                    val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;clipChildren=false;clipToPadding=false}
                    group.forEach{e->
                        val v=card(e)
                        if(first==null)first=v
                        if(lastCover==e.dir.path)restore=v
                        row.addView(v,LinearLayout.LayoutParams(0,WRAP_CONTENT,1f).apply{setMargins(dp(7),dp(7),dp(7),dp(7))})
                    }
                    repeat(cols-group.size){row.addView(View(this),LinearLayout.LayoutParams(0,1,1f).apply{setMargins(dp(7),0,dp(7),0)})}
                    list.addView(row,LinearLayout.LayoutParams(MATCH_PARENT,WRAP_CONTENT))
                }
                list.post{(restore?:first)?.requestFocus()}
            }
        }
    }
    private fun card(e:Entry):View{
        val frame=FrameLayout(this).apply{
            isFocusable=true;isClickable=true;contentDescription=e.title
            clipChildren=false;clipToPadding=false
            setPadding(dp(2),dp(2),dp(2),dp(2))
            background=gradient(0xFF3B6493.toInt(),0xFF233954.toInt(),15)
            setOnClickListener{lastCover=e.dir.path;startActivity(Intent(this@HdLibraryActivity,HdMenuActivity::class.java).putExtra("root",e.dir.path))}
        }
        val body=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL
            background=gradient(0xFF1A3458.toInt(),0xFF102039.toInt(),13)
            clipToOutline=true
        }
        frame.addView(body,FrameLayout.LayoutParams(MATCH_PARENT,WRAP_CONTENT))
        val bitmap=e.cover?.let{file->runCatching{
            val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true};BitmapFactory.decodeFile(file.path,bounds)
            if(bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192)null else{
                var sample=1;while(maxOf(bounds.outWidth,bounds.outHeight)/sample>512)sample*=2
                BitmapFactory.decodeFile(file.path,BitmapFactory.Options().apply{inSampleSize=sample})
            }
        }.getOrNull()}
        val art=FrameLayout(this).apply{
            background=gradient(0xFF244F85.toInt(),0xFF102344.toInt())
        }
        if(bitmap!=null){
            val picture=ImageView(this).apply{
                scaleType=if(bitmap.width>=bitmap.height*1.35f)ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
                setImageBitmap(bitmap);importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            art.addView(picture,FrameLayout.LayoutParams(MATCH_PARENT,MATCH_PARENT))
        }else{
            art.addView(Glyph("folder",0xFF88BBEF.toInt()),FrameLayout.LayoutParams(dp(62),dp(62),Gravity.CENTER))
        }
        body.addView(art,LinearLayout.LayoutParams(MATCH_PARENT,dp(artHeight)))
        val footer=LinearLayout(this).apply{
            orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
            background=gradient(0xFF28456A.toInt(),0xFF10233D.toInt())
            setPadding(dp(10),dp(7),dp(10),dp(8))
        }
        footer.addView(Glyph("folder",0xFFB7D9FF.toInt()),LinearLayout.LayoutParams(dp(24),dp(24)).apply{marginEnd=dp(8)})
        val meta=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        meta.addView(Ui.text(this,e.title,17f,0xFFF4F8FF.toInt(),true).apply{maxLines=1;ellipsize=TextUtils.TruncateAt.END})
        meta.addView(Ui.text(this,"USB HD • ${e.count} "+L.s("فيديو","videos"),12f,0xFFA9C8EB.toInt()).apply{maxLines=1;ellipsize=TextUtils.TruncateAt.END})
        footer.addView(meta,LinearLayout.LayoutParams(0,WRAP_CONTENT,1f))
        val play=Glyph("play",0xFFB7D9FF.toInt())
        footer.addView(play,LinearLayout.LayoutParams(dp(27),dp(27)).apply{marginStart=dp(7)})
        body.addView(footer,LinearLayout.LayoutParams(MATCH_PARENT,dp(56)))
        frame.setOnFocusChangeListener{v,focused->
            frame.background=if(focused)gradient(0xFFB5F8FF.toInt(),0xFF169EFF.toInt(),15,0xFF72DCFF.toInt(),2) else gradient(0xFF3B6493.toInt(),0xFF233954.toInt(),15)
            footer.background=if(focused)gradient(0xFF245EAA.toInt(),0xFF123C74.toInt()) else gradient(0xFF28456A.toInt(),0xFF10233D.toInt())
            v.animate().scaleX(if(focused)1.035f else 1f).scaleY(if(focused)1.035f else 1f).setDuration(150).start()
            v.elevation=if(focused)dp(12).toFloat() else 0f
            if(Build.VERSION.SDK_INT>=28){v.outlineAmbientShadowColor=0xFF26C6FF.toInt();v.outlineSpotShadowColor=0xFF26C6FF.toInt()}
        }
        return frame
    }
}
