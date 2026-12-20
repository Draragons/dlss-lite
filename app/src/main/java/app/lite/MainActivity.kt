package app.lite

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.Surface
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

class MainActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 96, 48, 48) }
        l.addView(TextView(this).apply {
            text = "1. Buka game lu dulu.\n2. Balik ke sini, tekan Mulai.\n3. Di dialog, pilih \"Satu aplikasi\" lalu pilih game lu.\n\nButuh Android 14 ke atas."
            textSize = 16f
        })
        l.addView(Button(this).apply { text = "Mulai"; setOnClickListener { go() } })
        l.addView(Button(this).apply {
            text = "Berhenti"
            setOnClickListener { stopService(Intent(this@MainActivity, FilterService::class.java)) }
        })
        setContentView(l)
    }

    private fun go() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            return
        }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        startActivityForResult(mpm.createScreenCaptureIntent(), 42)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(req: Int, res: Int, d: Intent?) {
        super.onActivityResult(req, res, d)
        if (req == 42 && res == RESULT_OK && d != null) {
            startForegroundService(Intent(this, FilterService::class.java).putExtra("code", res).putExtra("data", d))
            moveTaskToBack(true)
        }
    }
}

class FilterService : Service() {
    private var proj: MediaProjection? = null
    private var vd: VirtualDisplay? = null
    private var gl: GLSurfaceView? = null
    private var wm: WindowManager? = null
    private var rend: Renderer? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        if (i == null) { stopSelf(); return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("f", "Filter", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "f").setContentTitle("Filter visual aktif")
            .setSmallIcon(android.R.drawable.ic_menu_view).build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        val dpi = resources.displayMetrics.densityDpi
        val data = i.getParcelableExtra("data", Intent::class.java)!!
        val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(i.getIntExtra("code", 0), data)
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
            override fun onCapturedContentResize(width: Int, height: Int) {
                if (width > 0 && height > 0) {
                    rend?.resize(width, height)
                    vd?.resize(width, height, dpi)
                }
            }
        }, Handler(Looper.getMainLooper()))
        proj = p

        val m = getSystemService(WindowManager::class.java)
        wm = m
        val b = m.maximumWindowMetrics.bounds
        val w = b.width()
        val h = b.height()
        val r = Renderer(w, h) { s ->
            vd = p.createVirtualDisplay("f", w, h, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, s, null, null)
        }
        rend = r
        val v = GLSurfaceView(this).apply { setEGLContextClientVersion(2); setRenderer(r) }
        gl = v
        val lp = WindowManager.LayoutParams(
            -1, -1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        lp.fitInsetsTypes = 0
        lp.gravity = Gravity.TOP or Gravity.START
        m.addView(v, lp)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        vd?.release()
        proj?.stop()
        gl?.let { wm?.removeView(it) }
        super.onDestroy()
    }
}

class Renderer(w0: Int, h0: Int, private val ready: (Surface) -> Unit) : GLSurfaceView.Renderer {
    @Volatile private var w = w0
    @Volatile private var h = h0
    private lateinit var st: SurfaceTexture
    private var prog = 0
    private val mat = FloatArray(16)
    private val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).also { it.position(0) }

    fun resize(nw: Int, nh: Int) {
        w = nw
        h = nh
        if (::st.isInitialized) st.setDefaultBufferSize(nw, nh)
    }

    private val vs = """
        attribute vec2 p; uniform mat4 m; varying vec2 v;
        void main(){ v=(m*vec4(p*.5+.5,0.,1.)).xy; gl_Position=vec4(p,0.,1.); }
    """
    private val fs = """
        #extension GL_OES_EGL_image_external : require
        precision mediump float;
        varying vec2 v; uniform samplerExternalOES t; uniform vec2 px;
        vec3 S(vec2 o){ return texture2D(t, v+o*px).rgb; }
        vec3 aces(vec3 x){ return clamp((x*(2.51*x+.03))/(x*(2.43*x+.59)+.14),0.,1.); }
        void main(){
            vec3 o=S(vec2(0.));
            vec3 n=(S(vec2(1.,0.))+S(vec2(-1.,0.))+S(vec2(0.,1.))+S(vec2(0.,-1.)))*.25;
            vec3 w=(S(vec2(6.,0.))+S(vec2(-6.,0.))+S(vec2(0.,6.))+S(vec2(0.,-6.)))*.25;
            vec3 c=o+(o-n)*1.5+(o-w)*.65+max(w-.45,0.)*.5;
            c=mix(c,aces(c*1.15),.8);
            float l=dot(c,vec3(.2126,.7152,.0722));
            c=mix(vec3(l),c,1.15);
            vec2 d=v-.5; c*=1.-.35*dot(d,d)*1.6;
            gl_FragColor=vec4(clamp(c,0.,1.),1.);
        }
    """

    private fun sh(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        return s
    }

    override fun onSurfaceCreated(g: GL10?, c: EGLConfig?) {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        val T = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        GLES20.glBindTexture(T, t[0])
        GLES20.glTexParameteri(T, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(T, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(T, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(T, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        st = SurfaceTexture(t[0])
        st.setDefaultBufferSize(w, h)
        prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, sh(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(prog, sh(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(prog)
        ready(Surface(st))
    }

    override fun onSurfaceChanged(g: GL10?, wi: Int, hi: Int) { GLES20.glViewport(0, 0, wi, hi) }

    override fun onDrawFrame(g: GL10?) {
        st.updateTexImage()
        st.getTransformMatrix(mat)
        GLES20.glUseProgram(prog)
        val p = GLES20.glGetAttribLocation(prog, "p")
        GLES20.glEnableVertexAttribArray(p)
        GLES20.glVertexAttribPointer(p, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "m"), 1, false, mat, 0)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "px"), 1f / w, 1f / h)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }
}
