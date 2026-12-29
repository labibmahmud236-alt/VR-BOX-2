package com.labib.vrbox.gl

import android.graphics.Bitmap
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

object Gl {
    fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw RuntimeException("Shader compile failed: $log")
        }
        return shader
    }

    fun program(vertex: String, fragment: String): Int {
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, compileShader(GLES20.GL_VERTEX_SHADER, vertex))
        GLES20.glAttachShader(p, compileShader(GLES20.GL_FRAGMENT_SHADER, fragment))
        GLES20.glLinkProgram(p)
        val status = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) throw RuntimeException("Program link failed: ${GLES20.glGetProgramInfoLog(p)}")
        return p
    }

    fun floatBuffer(data: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder())
            .asFloatBuffer().apply { put(data); position(0) }

    /** Upload (or update) a 2D texture from a bitmap. Returns texture id. */
    fun uploadBitmap(bitmap: Bitmap, existingId: Int = 0): Int {
        val id = if (existingId != 0) existingId else {
            val ids = IntArray(1); GLES20.glGenTextures(1, ids, 0); ids[0]
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        return id
    }

    fun createExternalTexture(): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, ids[0])
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return ids[0]
    }
}

/** Interleaved position(3) + uv(2) triangle mesh. */
class Mesh(val vertices: FloatArray, val indices: ShortArray) {
    val vertexBuffer: FloatBuffer = Gl.floatBuffer(vertices)
    val indexBuffer = ByteBuffer.allocateDirect(indices.size * 2)
        .order(ByteOrder.nativeOrder()).asShortBuffer().apply { put(indices); position(0) }

    fun draw(program: Int) {
        val posLoc = GLES20.glGetAttribLocation(program, "aPos")
        val uvLoc = GLES20.glGetAttribLocation(program, "aUv")
        vertexBuffer.position(0)
        GLES20.glVertexAttribPointer(posLoc, 3, GLES20.GL_FLOAT, false, 20, vertexBuffer)
        GLES20.glEnableVertexAttribArray(posLoc)
        vertexBuffer.position(3)
        GLES20.glVertexAttribPointer(uvLoc, 2, GLES20.GL_FLOAT, false, 20, vertexBuffer)
        GLES20.glEnableVertexAttribArray(uvLoc)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, indices.size, GLES20.GL_UNSIGNED_SHORT, indexBuffer)
        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(uvLoc)
    }

    companion object {
        /**
         * Inside-out equirect sphere. Azimuth theta=0 faces -Z (front),
         * theta=+90deg faces +X (right). Default full 360 with the seam at
         * the back (u=0/1 behind the viewer, u=0.5 in front), matching
         * standard equirectangular panoramas.
         */
        fun sphere(
            radius: Float,
            thetaStart: Float = -PI.toFloat(),
            thetaEnd: Float = PI.toFloat(),
            uStart: Float = 0f,
            uEnd: Float = 1f
        ): Mesh {
            val latSeg = 32; val lonSeg = 48
            val verts = ArrayList<Float>()
            val idx = ArrayList<Short>()
            for (lat in 0..latSeg) {
                val phi = PI * lat / latSeg // 0 top .. PI bottom
                for (lon in 0..lonSeg) {
                    val t = lon.toFloat() / lonSeg
                    val theta = thetaStart + (thetaEnd - thetaStart) * t
                    val x = (radius * sin(phi) * sin(theta)).toFloat()
                    val y = (radius * cos(phi)).toFloat()
                    val z = (-radius * sin(phi) * cos(theta)).toFloat()
                    verts += x; verts += y; verts += z
                    verts += uStart + (uEnd - uStart) * t
                    verts += lat.toFloat() / latSeg
                }
            }
            for (lat in 0 until latSeg) for (lon in 0 until lonSeg) {
                val a = (lat * (lonSeg + 1) + lon).toShort()
                val b = (a + lonSeg + 1).toShort()
                idx += a; idx += b; idx += (a + 1).toShort()
                idx += b; idx += (b + 1).toShort(); idx += (a + 1).toShort()
            }
            return Mesh(verts.toFloatArray(), idx.toShortArray())
        }

        /**
         * Vertical screen, optionally curved around the viewer.
         * Local space: centred at origin, facing +Z, width/height in metres.
         * [curve] 0..1 bends the edges toward the viewer.
         */
        fun screen(width: Float, height: Float, curve: Float): Mesh {
            val seg = 32
            val verts = ArrayList<Float>(); val idx = ArrayList<Short>()
            val halfAngle = curve * 0.55f // radians each side at curve=1
            for (row in 0..1) {
                val y = if (row == 0) height / 2 else -height / 2
                val v = if (row == 0) 0f else 1f
                for (i in 0..seg) {
                    val t = i.toFloat() / seg // 0..1
                    val xFlat = (t - 0.5f) * width
                    val x: Float; val z: Float
                    if (halfAngle < 0.001f) { x = xFlat; z = 0f } else {
                        val radius = (width / 2f) / sin(halfAngle)
                        val a = (t - 0.5f) * 2f * halfAngle
                        x = (radius * sin(a)).toFloat()
                        z = (radius * (cos(a) - cos(halfAngle))).toFloat()
                    }
                    verts += x; verts += y; verts += z; verts += t; verts += v
                }
            }
            for (i in 0 until seg) {
                val a = i.toShort(); val b = (i + seg + 1).toShort()
                idx += a; idx += b; idx += (a + 1).toShort()
                idx += b; idx += (b + 1).toShort(); idx += (a + 1).toShort()
            }
            return Mesh(verts.toFloatArray(), idx.toShortArray())
        }

        fun quad(width: Float, height: Float): Mesh = screen(width, height, 0f)

        /** Fullscreen triangle strip quad in NDC for the distortion pass. */
        fun fullscreenQuad(): Mesh {
            val v = floatArrayOf(
                -1f, 1f, 0f, 0f, 1f,
                -1f, -1f, 0f, 0f, 0f,
                1f, 1f, 0f, 1f, 1f,
                1f, -1f, 0f, 1f, 0f
            )
            return Mesh(v, shortArrayOf(0, 1, 2, 2, 1, 3))
        }
    }
}

object Shaders {
    const val VERT = """
        attribute vec3 aPos;
        attribute vec2 aUv;
        uniform mat4 uMvp;
        varying vec2 vUv;
        void main() {
            vUv = aUv;
            gl_Position = uMvp * vec4(aPos, 1.0);
        }
    """

    /** 2D texture with UV sub-rect (for 3D side-by-side halves) and dim/brightness. */
    const val FRAG_2D = """
        precision mediump float;
        varying vec2 vUv;
        uniform sampler2D uTex;
        uniform vec4 uUvRect;   // x,y = offset, z,w = scale
        uniform float uDim;     // 1 = normal, 0 = black
        void main() {
            vec2 uv = uUvRect.xy + vUv * uUvRect.zw;
            vec4 c = texture2D(uTex, uv);
            gl_FragColor = vec4(c.rgb * uDim, 1.0);
        }
    """

    /** External OES texture (ExoPlayer / GeckoView SurfaceTexture) with ST matrix. */
    const val FRAG_OES = """
        #extension GL_OES_EGL_image_external : require
        precision mediump float;
        varying vec2 vUv;
        uniform samplerExternalOES uTex;
        uniform mat4 uStMatrix;
        uniform vec4 uUvRect;
        uniform float uDim;
        void main() {
            vec2 uv = uUvRect.xy + vUv * uUvRect.zw;
            vec2 st = (uStMatrix * vec4(uv, 0.0, 1.0)).xy;
            vec4 c = texture2D(uTex, st);
            gl_FragColor = vec4(c.rgb * uDim, 1.0);
        }
    """

    const val VERT_FS = """
        attribute vec3 aPos;
        attribute vec2 aUv;
        varying vec2 vUv;
        void main() { vUv = aUv; gl_Position = vec4(aPos.xy, 0.0, 1.0); }
    """

    /**
     * Cardboard-style barrel pre-distortion + hand cursor + status dot.
     * uEyeRect selects the left/right half of the side-by-side FBO.
     * Distortion polynomial follows the Cardboard viewer model
     * r' = r * (1 + k1 r^2 + k2 r^4), applied as the sampling warp.
     */
    const val FRAG_DISTORT = """
        precision mediump float;
        varying vec2 vUv;
        uniform sampler2D uTex;
        uniform vec4 uEyeRect;
        uniform float uK1;
        uniform float uK2;
        uniform float uBrightness;
        uniform vec2 uCursor;      // eye-local NDC -1..1, x>2 = hidden
        uniform float uCursorDown; // 1 while pinching
        uniform float uAspect;
        uniform float uHandMissing; // 1 = show amber dot
        uniform float uGaze;        // 0..1 dwell progress ring at centre, <0 hidden
        void main() {
            vec2 uv = vUv;
            vec2 cc = uv - 0.5;
            cc.x *= uAspect;
            float r2 = dot(cc, cc);
            float scale = 1.0 + uK1 * r2 + uK2 * r2 * r2;
            vec2 src = 0.5 + (uv - 0.5) * scale;
            vec3 col = vec3(0.0);
            if (src.x >= 0.0 && src.x <= 1.0 && src.y >= 0.0 && src.y <= 1.0) {
                vec2 fboUv = uEyeRect.xy + src * uEyeRect.zw;
                col = texture2D(uTex, fboUv).rgb;
            }
            // Hand cursor (view-space, same in both eyes)
            if (uCursor.x <= 2.0) {
                vec2 p = (uv * 2.0 - 1.0);
                vec2 d = p - uCursor;
                d.x *= uAspect;
                float dist = length(d);
                float ring = smoothstep(0.030, 0.026, dist) - smoothstep(0.020, 0.016, dist);
                float dot_ = smoothstep(0.008, 0.005, dist);
                vec3 cursorCol = uCursorDown > 0.5 ? vec3(0.35, 0.95, 0.45) : vec3(1.0, 0.85, 0.25);
                col = mix(col, cursorCol, clamp(ring + dot_, 0.0, 1.0));
                if (uCursorDown > 0.5) {
                    float fill = smoothstep(0.026, 0.010, dist) * 0.35;
                    col = mix(col, cursorCol, fill);
                }
            }
            // Gaze dwell ring at centre
            if (uGaze >= 0.0) {
                vec2 p = (uv * 2.0 - 1.0);
                p.x *= uAspect;
                float dist = length(p);
                float ang = atan(p.y, p.x); // -pi..pi
                float frac = (ang + 3.14159) / 6.28318;
                float ring = smoothstep(0.055, 0.050, dist) - smoothstep(0.042, 0.038, dist);
                if (frac <= uGaze) col = mix(col, vec3(0.4, 0.8, 1.0), ring);
            }
            // Hand-not-detected amber dot, top centre
            if (uHandMissing > 0.5) {
                vec2 p = uv - vec2(0.5, 0.94);
                p.x *= uAspect;
                if (length(p) < 0.018) col = vec3(1.0, 0.62, 0.1);
            }
            gl_FragColor = vec4(col * uBrightness, 1.0);
        }
    """
}
