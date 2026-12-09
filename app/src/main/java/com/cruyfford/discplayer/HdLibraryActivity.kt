package com.cruyfford.discplayer

import android.app.Activity
import android.content.*
import android.graphics.BitmapFactory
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
    private val executor=Executors.newSingleThreadExecutor()
    private var generation=0
    private var lastCover:String?=null
    private data class Entry(val dir:File,val title:String,val count:Int,val cover:File?)
    private fun dp(v:Int)=Ui.dp(this,v)
    private val receiver=object:BroadcastReceiver(){
        override fun onReceive(c:Context,i:Intent){refresh()}
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState);Ui.fullscreen(window)
        val column=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL;layoutDirection=L.dir
            setBackgroundColor(Ui.BG_BOTTOM);setPadding(dp(36),dp(24),dp(36),dp(20))
        }
        column.addView(Ui.text(this,L.s("مكتبة USB HD","USB HD Library"),30f,Ui.TEXT,true))
        column.addView(Ui.text(this,L.s("اختر غلافاً لفتح القائمة مباشرة","Select a cover to open its menu"),16f,Ui.SUB))
        val actions=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
        fun button(text:String,action:()->Unit)=Button(this).apply{this.text=text;setOnClickListener{action()}}
        actions.addView(button(L.s("رجوع","Back")){finish()})
        actions.addView(button(L.s("تحديث","Refresh")){refresh()})
        if(!FileBrowserActivity.hasAllFiles())actions.addView(button(L.s("صلاحية الملفات","File access")){FileBrowserActivity.askAllFiles(this)})
        column.addView(actions)
        status=Ui.text(this,"",16f,Ui.SUB);column.addView(status)
        val scroll=ScrollView(this).apply{clipChildren=false;clipToPadding=false}
        list=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;clipChildren=false;clipToPadding=false}
        scroll.addView(list);column.addView(scroll,LinearLayout.LayoutParams(MATCH_PARENT,0,1f))
        setContentView(column)
    }
    override fun onStart(){
        super.onStart()
        val f=IntentFilter().apply{
            addAction(Intent.ACTION_MEDIA_MOUNTED);addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED);addAction(Intent.ACTION_MEDIA_EJECT);addDataScheme("file")
        }
        if(Build.VERSION.SDK_INT>=33)registerReceiver(receiver,f,Context.RECEIVER_EXPORTED) else registerReceiver(receiver,f)
    }
    override fun onResume(){super.onResume();refresh()}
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
            runCatching{roots().forEach{scan(it,0,it)}}
            val sorted=found.sortedBy{it.title.lowercase()}
            runOnUiThread{
                if(g!=generation || isDestroyed || isFinishing)return@runOnUiThread
                status.text=if(sorted.isEmpty()) L.s("لم يتم العثور على قوائم. تحقق من الفلاش وصلاحية الملفات.","No menus found. Check USB and file access.") else L.s("${sorted.size} قائمة","${sorted.size} menus")
                val width=resources.displayMetrics.widthPixels/resources.displayMetrics.density-72f
                val cols=(width/160f).toInt().coerceIn(2,6)
                var first:View?=null;var restore:View?=null
                sorted.chunked(cols).forEach{group->
                    val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;clipChildren=false;clipToPadding=false}
                    group.forEach{e->
                        val v=card(e)
                        if(first==null)first=v
                        if(lastCover==e.dir.path)restore=v
                        row.addView(v,LinearLayout.LayoutParams(0,WRAP_CONTENT,1f).apply{setMargins(dp(5),dp(6),dp(5),dp(6))})
                    }
                    repeat(cols-group.size){row.addView(View(this),LinearLayout.LayoutParams(0,1,1f).apply{setMargins(dp(5),0,dp(5),0)})}
                    list.addView(row,LinearLayout.LayoutParams(MATCH_PARENT,WRAP_CONTENT))
                }
                list.post{(restore?:first)?.requestFocus()}
            }
        }
    }
    private fun card(e:Entry):View{
        val c=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_HORIZONTAL;setPadding(dp(8),dp(8),dp(8),dp(10))
            isFocusable=true;isClickable=true
            background=android.graphics.drawable.StateListDrawable().apply{
                addState(intArrayOf(android.R.attr.state_focused),Ui.rounded(this@HdLibraryActivity,0xFF21467D.toInt(),14,0xFF8EC6FF.toInt(),3))
                addState(intArrayOf(),Ui.rounded(this@HdLibraryActivity,0xFF172332.toInt(),14))
            }
            setOnClickListener{lastCover=e.dir.path;startActivity(Intent(this@HdLibraryActivity,HdMenuActivity::class.java).putExtra("root",e.dir.path))}
        }
        val bitmap=e.cover?.let{file->runCatching{
            val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true};BitmapFactory.decodeFile(file.path,bounds)
            if(bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192)null else{
                var sample=1;while(maxOf(bounds.outWidth,bounds.outHeight)/sample>384)sample*=2
                BitmapFactory.decodeFile(file.path,BitmapFactory.Options().apply{inSampleSize=sample})
            }
        }.getOrNull()}
        if(bitmap!=null)c.addView(ImageView(this).apply{scaleType=ImageView.ScaleType.FIT_CENTER;setImageBitmap(bitmap);contentDescription=e.title},LinearLayout.LayoutParams(MATCH_PARENT,dp(160)))
        else c.addView(Ui.text(this,"🎬",40f).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(MATCH_PARENT,dp(160)))
        c.addView(Ui.text(this,e.title,17f,Ui.TEXT,true).apply{gravity=Gravity.CENTER;maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END},LinearLayout.LayoutParams(MATCH_PARENT,dp(48)))
        c.addView(Ui.text(this,"USB HD · ${e.count} "+L.s("فيديو","videos"),13f,Ui.SUB).apply{gravity=Gravity.CENTER})
        return c
    }
}
