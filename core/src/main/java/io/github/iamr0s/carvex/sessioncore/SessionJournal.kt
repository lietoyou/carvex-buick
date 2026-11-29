package io.github.iamr0s.carvex.sessioncore

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.concurrent.Executors

data class SavedSessionLog(val key:String,val bytes:Long,val status:String) {
    val startedMillis get()=key.substringBefore('-').toLong()
    val sessionId get()=key.substringAfter('-')
}

/** One ordered disk writer for the whole process. The rotating UI preview is never an archive source. */
class SessionJournal internal constructor(private val dir:File):AutoCloseable {
    private val io=Executors.newSingleThreadExecutor{r->Thread(r,"projection-journal").apply{isDaemon=true}}
    private val entries=MutableStateFlow<List<SavedSessionLog>>(emptyList())
    val history=entries.asStateFlow()
    private val current=MutableStateFlow<String?>(null)
    val recording=current.asStateFlow()
    private val problem=MutableStateFlow<String?>(null)
    val error=problem.asStateFlow()
    private val name=Regex("""(\d{1,16}-[0-9a-f]{8})\.(open|complete|failed|interrupted)\.txt""")
    private var key:String?=null
    private var out:FileOutputStream?=null
    private fun file(k:String,status:String)=File(dir,"$k.$status.txt")
    private fun refresh(){
        entries.value=(dir.listFiles()?:throw IOException("Cannot list session logs")).mapNotNull { f->
            val match=name.matchEntire(f.name)?:return@mapNotNull null
            val (k,status)=match.destructured
            if(k==key || !f.isFile)null else SavedSessionLog(k,f.length(),if(status=="open")"interrupted" else status)
        }.sortedByDescending{it.startedMillis}
    }
    private fun relabel(k:String,status:String){
        if(!file(k,"open").renameTo(file(k,status)))throw IOException("Cannot finalize session $k")
    }
    private fun task(block:()->Unit)=io.execute{
        try{block()}catch(e:Exception){problem.value=e.message?:e.javaClass.simpleName}
    }
    init { task{
        check(dir.isDirectory || dir.mkdirs()){"Cannot create session log directory"}
        // An .open file from another process lifetime has no trustworthy end marker.
        dir.listFiles()?.forEach{f->name.matchEntire(f.name)?.let{m->
            if(m.groupValues[2]=="open")relabel(m.groupValues[1],"interrupted")
        }}
        refresh()
    } }
    internal fun begin(k:String,includeRecentStarts:Boolean=false,header:()->String)=task{
        check(name.matches("$k.open.txt"))
        key?.let{finishNow(it,"interrupted","Superseded before session end")}
        check(dir.isDirectory || dir.mkdirs())
        val f=file(k,"open")
        check(f.createNewFile()){"Session log already exists"}
        key=k
        out=FileOutputStream(f)
        write(header())
        if(includeRecentStarts){
            val now=k.substringBefore('-').toLong()
            entries.value.take(4).filter{now-it.startedMillis in 0..900_000L}.forEach{entry->
                val detail=try{startupSummary(entry)}catch(_:IOException){"startup details unavailable"}
                write("Previous connection ${entry.key} archive=${entry.status}: $detail")
            }
        }
        current.value=k
    }
    // Read only bounded ends, even after a long drive. The archives survive a host force-stop.
    private fun startupSummary(entry:SavedSessionLog):String {
        val marker=" [${entry.sessionId}] "
        return RandomAccessFile(file(entry.key,entry.status),"r").use{input->
            fun read(size:Int)=ByteArray(size).also{input.readFully(it)}.toString(Charsets.UTF_8)
            val head=read(minOf(input.length(),96L*1024).toInt())
            val tail=if(input.filePointer==input.length())"" else {
                input.seek(maxOf(input.filePointer,input.length()-16L*1024));read((input.length()-input.filePointer).toInt())
            }
            var stage="not recorded";var record=false;var failure:String?=null
            for(line in (head+"\n"+tail).lineSequence()){
                val event=line.substringAfter(marker,"")
                when{
                    event.startsWith("stage ")->stage=event.removePrefix("stage ").take(32)
                    event.startsWith("Receiver video RECORD accepted")->record=true
                    event.startsWith("failure: ")->failure=event.removePrefix("failure: ").take(160)
                }
            }
            "lastObservedStage=$stage videoRECORD=${if(record)"seen" else "not observed"}"+(failure?.let{" error=$it"}?:"")
        }
    }
    private fun write(text:String){
        val stream=out?:return
        try{stream.write((text+"\n").toByteArray(Charsets.UTF_8))}
        catch(e:IOException){out=null;runCatching{stream.close()};current.value=null;throw e}
    }
    internal fun line(k:String,line:String)=task{if(key==k)write(line)}
    private fun finishNow(k:String,status:String,footer:String){
        if(key!=k)return
        try{
            write(footer)
            val result=if(out==null)"interrupted" else status
            out?.close();out=null
            relabel(k,result)
        }finally{
            runCatching{out?.close()};out=null;key=null;current.value=null;refresh()
        }
    }
    internal fun finish(k:String,failed:Boolean,footer:String)=task{finishNow(k,if(failed)"failed" else "complete",footer)}
    private suspend fun <T> ordered(block:()->T):T {
        val done=CompletableDeferred<T>()
        io.execute{try{done.complete(block())}catch(e:Exception){done.completeExceptionally(e)}}
        return done.await()
    }
    /** Open and measure in writer order. A slow document provider cannot stall projection logging. */
    suspend fun export(k:String,destination:OutputStream)=withContext(Dispatchers.IO+NonCancellable){
        val (input,size)=ordered{
            require(name.matches("$k.open.txt"))
            val f=listOf("open","complete","failed","interrupted").map{file(k,it)}.first{it.isFile}
            f.inputStream() to f.length()
        }
        input.use{
            val buffer=ByteArray(32*1024);var left=size
            while(left>0){
                val n=it.read(buffer,0,minOf(left,buffer.size.toLong()).toInt())
                if(n<=0)throw IOException("Incomplete log snapshot")
                destination.write(buffer,0,n);left-=n
            }
        }
    }
    suspend fun delete(k:String)=ordered{
        require(k!=key && name.matches("$k.open.txt"))
        val f=listOf("complete","failed","interrupted","open").map{file(k,it)}.first{it.isFile}
        check(f.delete()){"Cannot delete session log"};refresh()
    }
    internal suspend fun awaitWrites()=ordered{}
    override fun close(){try{io.submit{out?.close();out=null}.get()}finally{io.shutdown()}}
}
