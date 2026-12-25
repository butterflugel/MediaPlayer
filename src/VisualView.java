package com.butterflugel.mediaplayer;

import android.content.Context;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import java.nio.*;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

public class VisualView extends GLSurfaceView implements GLSurfaceView.Renderer {
    public static final String[] STYLES = {"Tunnel", "Fractal zoom", "Kaleidoscope", "Plasma"};
    public volatile int style;
    public volatile float bass, mid, treble;
    private float sb, sm, st, phase;
    private int program, width, height;
    private long last;
    private FloatBuffer quad;

    private static final String VERTEX = "attribute vec2 p;void main(){gl_Position=vec4(p,0.0,1.0);}";
    private static final String FRAGMENT =
        "#ifdef GL_FRAGMENT_PRECISION_HIGH\nprecision highp float;\n#else\nprecision mediump float;\n#endif\n" +
        "uniform vec2 res;uniform float t,b,m,h;uniform int s;" +
        "vec3 pal(float x){return 0.5+0.5*cos(6.2831*(x+vec3(0.0,0.33,0.67)));}" +
        "void main(){vec2 u=(2.0*gl_FragCoord.xy-res)/min(res.x,res.y);float r=length(u)+0.001;float a=atan(u.y,u.x);vec3 c=vec3(0.0);" +
        "if(s==0){float z=1.0/r+t*0.8;float g=abs(sin(z*6.0+b*3.0))*abs(sin(a*6.0+sin(z)*2.0+m*3.0));" +
        "c=pal(z*0.08+t*0.05)*(pow(1.0-g,4.0)+h*0.3)*smoothstep(0.0,0.6,r)*(0.8+b);}" +
        "else if(s==1){for(int i=0;i<5;i++){float f=fract(float(i)/5.0+t*0.12);float k=mix(8.0,0.3,f);" +
        "float n=t*0.1+m*0.3;vec2 q=mat2(cos(n),-sin(n),sin(n),cos(n))*u*k;q=abs(fract(q)-0.5);" +
        "float d=min(abs(q.x-q.y),abs(length(q)-0.3-b*0.15));" +
        "c+=pal(float(i)*0.2+t*0.05)*(0.012+h*0.01)/(d+0.015)*f*(1.0-f);}}" +
        "else if(s==2){float n=3.14159/6.0;a=abs(mod(a+t*0.15,2.0*n)-n);vec2 q=vec2(cos(a),sin(a))*r;" +
        "for(int i=0;i<4;i++){q=abs(q*1.5)-vec2(0.8+b*0.3,0.4+m*0.2);float d=abs(length(q)-0.5);" +
        "c+=pal(r+float(i)*0.15+t*0.1)*(0.015+h*0.02)/(d+0.03);}c*=0.6;}" +
        "else{vec2 q=u*(2.0+b);for(int i=1;i<5;i++){float f=float(i);q+=vec2(sin(q.y*f+t+m*2.0),cos(q.x*f-t*0.7+h*2.0))*0.6/f;}" +
        "c=pal((q.x+q.y)*0.15+t*0.05)*(0.5+0.4*sin(q.x*2.0)+b*0.4);}" +
        "gl_FragColor=vec4(c,1.0);}";

    public VisualView(Context c) {
        super(c);
        setEGLContextClientVersion(2);
        setRenderer(this);
    }

    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (w > 1 && h > 1) getHolder().setFixedSize(w / 2, h / 2);
    }

    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, compile(GLES20.GL_VERTEX_SHADER, VERTEX));
        GLES20.glAttachShader(program, compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT));
        GLES20.glBindAttribLocation(program, 0, "p");
        GLES20.glLinkProgram(program);
        quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quad.put(new float[]{-1, -1, 1, -1, -1, 1, 1, 1}).position(0);
    }

    private int compile(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        return shader;
    }

    public void onSurfaceChanged(GL10 gl, int w, int h) {
        width = w;
        height = h;
        GLES20.glViewport(0, 0, w, h);
    }

    public void onDrawFrame(GL10 gl) {
        long now = System.nanoTime();
        float step = last == 0 ? 0 : Math.min(0.1f, (now - last) / 1e9f);
        last = now;
        sb += (bass - sb) * 0.2f;
        sm += (mid - sm) * 0.2f;
        st += (treble - st) * 0.2f;
        phase = (phase + step * (0.5f + sb)) % 628.318f;
        GLES20.glUseProgram(program);
        GLES20.glUniform2f(at("res"), width, height);
        GLES20.glUniform1f(at("t"), phase);
        GLES20.glUniform1f(at("b"), sb);
        GLES20.glUniform1f(at("m"), sm);
        GLES20.glUniform1f(at("h"), st);
        GLES20.glUniform1i(at("s"), style);
        GLES20.glEnableVertexAttribArray(0);
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    private int at(String name) {
        return GLES20.glGetUniformLocation(program, name);
    }
}
