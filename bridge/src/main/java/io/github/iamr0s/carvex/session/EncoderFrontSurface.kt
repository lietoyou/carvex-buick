package io.github.iamr0s.carvex.session
import io.github.iamr0s.carvex.sessioncore.*
import android.graphics.SurfaceTexture
import android.graphics.Bitmap
import android.opengl.GLUtils
import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow

fun interface BackdropSource {
    /** Each bitmap is owned by the collector; decoding happens off the encoder and EGL threads. */
    fun frames(view:CastViewport, limit:Int):Flow<Bitmap>
}

/** Front surface between the picture source and the encoder input surface.
 *
 * The picture source - the CarWith host or the app-owned virtual display - renders into [surface]
 * instead of the codec's own input surface. The latest image stays bound to the texture. In
 * clocked mode the EGL thread submits that image on the output timeline; otherwise submissions
 * are driven by the source or an explicit repeat.
 *
 * That repeat is the whole point. MediaCodec has no "produce one more frame" parameter: with surface
 * input the only way to make the encoder emit anything is to submit a buffer, and the platform's own
 * repeat-previous-frame-after hint is optional for encoders - this device ignores it, which is why a
 * still picture used to silence the media stream completely. Resubmitting the held frame gives that
 * still picture the small P frame it needs, and it works for both picture sources, because neither
 * of them knows it is talking to a front surface rather than to the codec.
 *
 * Requests are never queued: a new request while one is pending replaces it, which is the right
 * model for real-time projection. [create] returns null when EGL cannot be brought up, and the
 * caller then hands the codec surface to the source directly, exactly as before. */
class EncoderFrontSurface private constructor(
    private val width:Int,private val height:Int,
    private val thread:HandlerThread,private val handler:Handler,private val log:(String)->Unit,
    private val display:EGLDisplay,private val context:EGLContext,private val window:EGLSurface,
    private val texture:SurfaceTexture,private val textureId:Int,
    private val program:Int,private val matrix:Int,private val sampler:Int,private val quad:FloatBuffer,
    private val viewport:CastViewport?,private val backdrop:Backdrop?,private val cursorProgram:Int,fixedFps:Int?
):AutoCloseable {
    /** Where the picture source renders. The encoder only ever sees what this blits. */
    val surface:Surface=Surface(texture)
    private val pending=AtomicBoolean(false)
    private val fresh=AtomicBoolean(false)
    private val arrivals=AtomicLong()
    private val submissions=AtomicLong()
    val inputCallbacks:Long get()=arrivals.get()
    val composedFrames:Long get()=submissions.get()
    private val closed=AtomicBoolean(false)
    private val drawFailure=AtomicBoolean(false)
    private val transform=FloatArray(16)
    private val pointer=AtomicReference<PadPoint?>()
    internal val supportsCursor get()=cursorProgram!=0
    internal fun cursor(point:PadPoint?){
        if(supportsCursor && pointer.getAndSet(point)!=point)repeat()
    }
    /** Shortest gap between two blits; 0 keeps every frame. See [markFresh]. */
    @Volatile private var minIntervalNs=0L
    /** When a frame actually reached the codec; read and written on the GL thread only. */
    private var lastBlitNs=0L
    private val cadence=fixedFps?.let(::CanvasCadence)
    private val tick=object:Runnable {
        override fun run() {
            if(closed.get())return
            val clock=checkNotNull(cadence)
            clock.due(System.nanoTime())?.let{draw(it)}
            if(!closed.get())handler.postDelayed(this,clock.delayMsAfterDraw(System.nanoTime()))
        }
    }

    /** Submits the newest frame again. The picture did not change, so the codec codes it as a skip
     *  P frame; that small repeat is what keeps a still source producing media packets. */
    fun repeat(){if(cadence==null)schedule{draw()}}

    private fun schedule(work:()->Unit){if(!closed.get()&&pending.compareAndSet(false,true))handler.post(work)}

    /** Shortest gap between two submitted frames. The codec's own frame-rate parameters are hints it
     *  is free to ignore, so a rate that must actually hold has to be enforced here. */
    fun setMinInterval(nanoseconds:Long){minIntervalNs=nanoseconds.coerceAtLeast(0)}

    private fun draw(ptsNs:Long?=null){
        if(closed.get())return
        pending.set(false)
        try {
            if(!EGL14.eglMakeCurrent(display,window,window,context))return
            // Only a real submission may cross to the producer side: asking again while the source is
            // still would block this thread until it decides to submit something.
            if(fresh.getAndSet(false))texture.updateTexImage()
            texture.getTransformMatrix(transform)
            if(viewport==null || viewport.fullCanvas) GLES20.glViewport(0,0,width,height) else {
                GLES20.glClearColor(15f/255,17f/255,21f/255,1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                backdrop?.let{
                    it.update(log)
                    if(it.ready) {
                        GLES20.glViewport(0,0,width,height)
                        paint(it.program,GLES20.GL_TEXTURE_2D,it.texture,it.sampler,it.matrix,BITMAP_MATRIX)
                    }
                }
                GLES20.glViewport(viewport.left,viewport.bottom,viewport.inputWidth,viewport.inputHeight)
            }
            paint(program,GLES11Ext.GL_TEXTURE_EXTERNAL_OES,textureId,sampler,matrix,transform)
            pointer.get()?.let { paintCursor(it) }
            if(ptsNs!=null)check(EGLExt.eglPresentationTimeANDROID(display,window,ptsNs))
            if(EGL14.eglSwapBuffers(display,window))submissions.incrementAndGet()
            lastBlitNs=System.nanoTime()
        }catch(t:Throwable){
            if(drawFailure.compareAndSet(false,true))log("front-surface-draw-failed")
        }
    }

    private fun paintCursor(point:PadPoint){
        val v=viewport?:return
        val (x,y)=v.cursorPixel(point)
        val radius=(minOf(v.inputWidth,v.inputHeight)*.016f).roundToInt().coerceIn(6,22)
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
        GLES20.glScissor(v.left,v.bottom,v.inputWidth,v.inputHeight)
        GLES20.glViewport(x-radius,y-radius,2*radius+1,2*radius+1)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA,GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glUseProgram(cursorProgram)
        // The video pass already bound this quad's position and UV attributes at indices 0 and 1.
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
    }

    private fun paint(program:Int,target:Int,id:Int,sampler:Int,matrix:Int,transform:FloatArray){
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(target,id)
            GLES20.glUniform1i(sampler,0)
            GLES20.glUniformMatrix4fv(matrix,1,false,transform,0)
            quad.position(0)
            GLES20.glVertexAttribPointer(0,2,GLES20.GL_FLOAT,false,16,quad)
            GLES20.glEnableVertexAttribArray(0)
            quad.position(2)
            GLES20.glVertexAttribPointer(1,2,GLES20.GL_FLOAT,false,16,quad)
            GLES20.glEnableVertexAttribArray(1)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4)
    }

    override fun close(){
        if(!closed.compareAndSet(false,true))return
        handler.removeCallbacks(tick)
        val done=CountDownLatch(1)
        val release=Runnable{
            try {
                texture.setOnFrameAvailableListener(null)
                backdrop?.close()
                if(cursorProgram!=0)GLES20.glDeleteProgram(cursorProgram)
                GLES20.glDeleteProgram(program)
                EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT)
                runCatching{EGL14.eglDestroySurface(display,window)}
                runCatching{EGL14.eglDestroyContext(display,context)}
                runCatching{EGL14.eglTerminate(display)}
                runCatching{texture.release()}
                runCatching{surface.release()}
            }finally{done.countDown()}
        }
        if(Thread.currentThread()===thread)release.run() else handler.post(release)
        // A wedged GL thread must not stall session teardown; the thread dies with the process anyway.
        runCatching{done.await(2,TimeUnit.SECONDS)}
        thread.quitSafely()
    }

    companion object {
        private class Backdrop(val texture:Int,val program:Int,val sampler:Int,val matrix:Int) {
            private val next = AtomicReference<Bitmap?>()
            private var job:Job? = null
            var ready = false
                private set
            fun start(source:BackdropSource, view:CastViewport, limit:Int, log:(String)->Unit) {
                job = CoroutineScope(Dispatchers.IO).launch {
                    try { source.frames(view,limit).collect { next.getAndSet(it)?.recycle() } }
                    catch(e:CancellationException){ throw e }
                    catch(_:Exception){ log("backdrop-unavailable") }
                    catch(_:OutOfMemoryError){ log("backdrop-unavailable") }
                }.also { it.invokeOnCompletion { next.getAndSet(null)?.recycle() } }
            }
            fun update(log:(String)->Unit) {
                val image = next.getAndSet(null) ?: return
                try {
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,texture)
                    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D,0,image,0)
                    ready = GLES20.glGetError() == GLES20.GL_NO_ERROR
                    if(!ready) log("backdrop-unavailable")
                } catch(_:RuntimeException){ ready=false; log("backdrop-unavailable") }
                finally { image.recycle() }
            }
            fun close() {
                job?.cancel()
                GLES20.glDeleteTextures(1,intArrayOf(texture),0)
                GLES20.glDeleteProgram(program)
            }
        }
        private val BITMAP_MATRIX=floatArrayOf(1f,0f,0f,0f,0f,-1f,0f,0f,0f,0f,1f,0f,0f,1f,0f,1f)
        /** EGL_ANDROID_recordable: the surface an encoder consumes. android.opengl.EGL14 does not
         *  expose this attribute as a constant, so it is spelled out here. */
        private const val EGL_RECORDABLE_ANDROID=0x3142
        private const val VERTEX=
            "attribute vec4 aPosition;\n"+
            "attribute vec4 aTexture;\n"+
            "uniform mat4 uMatrix;\n"+
            "varying vec2 vTexture;\n"+
            "void main(){gl_Position=aPosition;vTexture=(uMatrix*aTexture).xy;}\n"
        private const val FRAGMENT=
            "#extension GL_OES_EGL_image_external : require\n"+
            "precision mediump float;\n"+
            "uniform samplerExternalOES uSampler;\n"+
            "varying vec2 vTexture;\n"+
            "void main(){gl_FragColor=texture2D(uSampler,vTexture);}\n"
        private const val CURSOR_VERTEX=
            "attribute vec4 aPosition; attribute vec2 aTexture; varying vec2 vTexture;"+
            "void main(){gl_Position=aPosition;vTexture=aTexture;}"
        private const val CURSOR_FRAGMENT=
            "precision mediump float; varying vec2 vTexture;"+
            "void main(){float r=length(vTexture*2.0-1.0);"+
            "float ink=1.0-smoothstep(0.63,0.76,r);"+
            "gl_FragColor=vec4(vec3(0.08+0.92*ink),1.0-smoothstep(0.86,1.0,r));}"

        /** Builds the front surface, or null when this device refuses the EGL setup. */
        fun create(width:Int,height:Int,target:Surface,viewport:CastViewport?=null,background:BackdropSource?=null,fixedFps:Int?=null,log:(String)->Unit):EncoderFrontSurface? {
            if(width<=0||height<=0)return null
            val thread=HandlerThread("encoder-front").apply{start()}
            val handler=Handler(thread.looper)
            val ready=CountDownLatch(1)
            var built:EncoderFrontSurface?=null
            handler.post{
                try{built=build(width,height,target,thread,handler,viewport,background,fixedFps,log)}
                finally{ready.countDown()}
            }
            if(!runCatching{ready.await(5,TimeUnit.SECONDS)}.getOrDefault(false)){
                // A document provider may finish decoding after the caller has abandoned this surface.
                handler.post{try{built?.close()}finally{thread.quitSafely()}}
                log("front-surface-off")
                return null
            }
            val result=built
            if(result==null){log("front-surface-off");thread.quitSafely()}else log("front-surface-on")
            return result
        }

        private fun build(width:Int,height:Int,target:Surface,thread:HandlerThread,handler:Handler,viewport:CastViewport?,background:BackdropSource?,fixedFps:Int?,log:(String)->Unit):EncoderFrontSurface? {
            var display:EGLDisplay=EGL14.EGL_NO_DISPLAY
            var context:EGLContext=EGL14.EGL_NO_CONTEXT
            var window:EGLSurface=EGL14.EGL_NO_SURFACE
            var program=0
            try {
                display=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
                check(display!=EGL14.EGL_NO_DISPLAY){"no EGL display"}
                val version=IntArray(2)
                check(EGL14.eglInitialize(display,version,0,version,1)){"eglInitialize failed"}
                val configs=arrayOfNulls<EGLConfig>(1)
                val count=IntArray(1)
                val attributes=intArrayOf(
                    EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,EGL14.EGL_ALPHA_SIZE,8,
                    EGL14.EGL_RENDERABLE_TYPE,EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE,EGL14.EGL_WINDOW_BIT,
                    EGL_RECORDABLE_ANDROID,1,
                    EGL14.EGL_NONE)
                check(EGL14.eglChooseConfig(display,attributes,0,configs,0,1,count,0)&&count[0]>=1){"no EGL config"}
                val config=configs[0]?:error("no EGL config")
                context=EGL14.eglCreateContext(display,config,EGL14.EGL_NO_CONTEXT,intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE),0)
                check(context!=EGL14.EGL_NO_CONTEXT){"eglCreateContext failed"}
                window=EGL14.eglCreateWindowSurface(display,config,target,intArrayOf(EGL14.EGL_NONE),0)
                check(window!=EGL14.EGL_NO_SURFACE){"eglCreateWindowSurface failed"}
                check(EGL14.eglMakeCurrent(display,window,window,context)){"eglMakeCurrent failed"}
                if(fixedFps!=null)EGL14.eglSwapInterval(display,0)
                val names=IntArray(1)
                GLES20.glGenTextures(1,names,0)
                val textureId=names[0]
                check(textureId!=0){"glGenTextures failed"}
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,textureId)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE)
                program=buildProgram()
                val limit=IntArray(1)
                val backdrop=if(background!=null && viewport!=null) runCatching {
                        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE,limit,0)
                        check(limit[0]>0)
                        val id=IntArray(1);GLES20.glGenTextures(1,id,0)
                        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,id[0])
                        for(key in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_TEXTURE_MAG_FILTER))
                            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,key,GLES20.GL_LINEAR)
                        for(key in intArrayOf(GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_TEXTURE_WRAP_T))
                            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,key,GLES20.GL_CLAMP_TO_EDGE)
                        val bg=buildProgram("precision mediump float;uniform sampler2D uSampler;varying vec2 vTexture;void main(){gl_FragColor=texture2D(uSampler,vTexture);}")
                        Backdrop(id[0],bg,GLES20.glGetUniformLocation(bg,"uSampler"),GLES20.glGetUniformLocation(bg,"uMatrix"))
                }.onFailure{log("backdrop-unavailable")}.getOrNull() else null
                val texture=SurfaceTexture(textureId).apply{setDefaultBufferSize(viewport?.inputWidth?:width,viewport?.inputHeight?:height)}
                val cursorProgram=if(viewport==null)0 else runCatching { buildProgram(CURSOR_FRAGMENT,CURSOR_VERTEX) }
                    .onFailure { log("cursor-overlay-unavailable") }.getOrDefault(0)
                val created=EncoderFrontSurface(width,height,thread,handler,log,display,context,window,texture,textureId,
                    program,GLES20.glGetUniformLocation(program,"uMatrix"),GLES20.glGetUniformLocation(program,"uSampler"),quad(),viewport,backdrop,cursorProgram,fixedFps)
                // The listener runs on the GL thread, so a submission and the blit that answers it never
                // race; the pending flag collapses a burst into one blit.
                texture.setOnFrameAvailableListener({created.markFresh()},handler)
                if(background!=null && viewport!=null) backdrop?.start(background,viewport,minOf(4096,limit[0]),log)
                return created
            }catch(t:Throwable){
                log("front-surface-rejected")
                runCatching{EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT)}
                runCatching{if(window!=EGL14.EGL_NO_SURFACE)EGL14.eglDestroySurface(display,window)}
                runCatching{if(context!=EGL14.EGL_NO_CONTEXT)EGL14.eglDestroyContext(display,context)}
                runCatching{if(display!=EGL14.EGL_NO_DISPLAY)EGL14.eglTerminate(display)}
                runCatching{if(program!=0)GLES20.glDeleteProgram(program)}
                return null
            }
        }

        private fun buildProgram(fragmentSource:String=FRAGMENT,vertexSource:String=VERTEX):Int {
            val vertex=compileShader(GLES20.GL_VERTEX_SHADER,vertexSource)
            val fragment=compileShader(GLES20.GL_FRAGMENT_SHADER,fragmentSource)
            val program=GLES20.glCreateProgram()
            GLES20.glAttachShader(program,vertex)
            GLES20.glAttachShader(program,fragment)
            GLES20.glBindAttribLocation(program,0,"aPosition")
            GLES20.glBindAttribLocation(program,1,"aTexture")
            GLES20.glLinkProgram(program)
            val status=IntArray(1)
            GLES20.glGetProgramiv(program,GLES20.GL_LINK_STATUS,status,0)
            GLES20.glDeleteShader(vertex)
            GLES20.glDeleteShader(fragment)
            check(status[0]==GLES20.GL_TRUE){"program link failed"}
            return program
        }

        private fun compileShader(type:Int,source:String):Int {
            val shader=GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader,source)
            GLES20.glCompileShader(shader)
            val status=IntArray(1)
            GLES20.glGetShaderiv(shader,GLES20.GL_COMPILE_STATUS,status,0)
            check(status[0]==GLES20.GL_TRUE){"shader compile failed"}
            return shader
        }

        /** Full-screen triangle strip with the texture coordinates the SurfaceTexture matrix expects. */
        private fun quad():FloatBuffer {
            val data=floatArrayOf(
                -1f,-1f,0f,0f,
                1f,-1f,1f,0f,
                -1f,1f,0f,1f,
                1f,1f,1f,1f)
            return ByteBuffer.allocateDirect(data.size*4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply{put(data);position(0)}
        }
    }

    private fun markFresh(){
        if(closed.get())return
        arrivals.incrementAndGet()
        fresh.set(true)
        if(cadence!=null){
            // Release producer buffers at source speed; only the clock submits to the encoder.
            if(drain() && cadence.start(System.nanoTime()))tick.run()
            return
        }
        // A repeat request is never throttled - it happens once a second and is what keeps a still
        // picture alive. Real submissions are: one arriving faster than the requested rate is consumed
        // without being drawn, so the encoder is fed no more frames than the rate allows.
        // A frame arriving at exactly the target interval must not be dropped: clock jitter around
        // the boundary would turn a source that already runs at the requested rate into roughly half
        // of it, and the result reads as stutter rather than as a rate limit. The margin leaves real
        // overshoot limited while keeping that boundary harmless.
        val min=minIntervalNs
        if(min>0L&&System.nanoTime()-lastBlitNs<min-min/8)schedule{drain()} else schedule{draw()}
    }

    /** Consumes a submission without drawing it. Skipping this would leave the picture source blocked
     *  in queueBuffer once its buffer queue fills up, which is worse than the frame meant to be
     *  dropped: the source would stall instead of merely being sampled less often. */
    private fun drain():Boolean {
        pending.set(false)
        if(closed.get())return false
        return try {
            if(!EGL14.eglMakeCurrent(display,window,window,context))return false
            if(fresh.getAndSet(false))texture.updateTexImage()
            true
        }catch(t:Throwable){
            if(drawFailure.compareAndSet(false,true))log("front-surface-draw-failed")
            false
        }
    }
}

/** Content top-left touch coordinates to a pixel center in the bottom-left EGL viewport. */
internal fun CastViewport.cursorPixel(p:PadPoint)=Pair(
    left+(p.x*(inputWidth-1)).roundToInt(), bottom+inputHeight-1-(p.y*(inputHeight-1)).roundToInt())
