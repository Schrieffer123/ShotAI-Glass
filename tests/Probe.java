package com.local.shotai.glass;

import android.graphics.*;
import android.media.ImageReader;
import android.util.Log;
import java.io.*;
import java.net.*;

public class Probe extends android.app.Activity {
    static int code, calls;
    static ByteArrayOutputStream payload;
    static class Fake extends HttpURLConnection {
        Fake(URL url) { super(url); }
        public boolean usingProxy(){return false;}
        public void connect(){}
        public void disconnect(){}
        public OutputStream getOutputStream(){return payload = new ByteArrayOutputStream();}
        public int getResponseCode(){calls++; return code;}
        public InputStream getInputStream(){
            return new ByteArrayInputStream("{\"choices\":[{\"message\":{\"content\":\"1. A\"}}]}".getBytes());
        }
        public InputStream getErrorStream(){return null;}
    }
    static void check(boolean ok, String name){
        if(!ok) throw new AssertionError(name);
        Log.i("GlassProbe","PASS "+name);
    }
    public void onCreate(android.os.Bundle b){
        super.onCreate(b);
        new Thread(()->{
            try {
                URL.setURLStreamHandlerFactory(protocol -> "fixture".equals(protocol) ?
                    new URLStreamHandler(){protected URLConnection openConnection(URL u){return new Fake(u);}} : null);
                Prefs p = new Prefs(this);
                p.setBaseUrl("fixture://mock/v1");
                p.setApiKey("dummy-test-value");
                check("dummy-test-value".equals(new Prefs(this).apiKey()) &&
                    !getSharedPreferences("shotai",0).getAll().toString().contains("dummy-test-value"),"keystore");
                Bitmap bmp=Bitmap.createBitmap(1080,2400,Bitmap.Config.ARGB_8888);
                check(ScreenCapture.isBlack(bmp),"black");
                Canvas canvas=new Canvas(bmp);
                canvas.drawColor(Color.WHITE);
                Paint paint=new Paint();paint.setTextSize(52);
                canvas.drawText("1. 2 + 2 = ?   A. 4   B. 5",50,200,paint);
                check(!ScreenCapture.isBlack(bmp),"nonblack");
                for(int status:new int[]{200,400,401,403,413,429,500,550}){
                    calls=0; code=status;
                    VisionClient.Result r=VisionClient.ask(p,bmp);
                    check(calls==((code==413||code==550)?2:1) && (code==200 ? r.ok && "1. A".equals(r.text) : !r.ok),"HTTP "+code+" calls="+calls);
                }
                String json=payload.toString("UTF-8");
                check(json.contains("image_url") && !json.contains("thinking"),"custom payload");
                ScreenCapture sc=new ScreenCapture();
                check(sc.grab(0,10)==null,"timeout");
                ImageReader ir=ImageReader.newInstance(1080,2400,PixelFormat.RGBA_8888,3);
                android.view.Surface surface=ir.getSurface();
                Canvas dest=surface.lockCanvas(null);
                dest.drawBitmap(bmp,0,0,null);
                surface.unlockCanvasAndPost(dest);
                java.lang.reflect.Field latest=ScreenCapture.class.getDeclaredField("latest");
                latest.setAccessible(true); latest.set(sc,ir.acquireLatestImage());
                Bitmap frame=sc.grab(-1,10);
                check(frame!=null && frame.getWidth()==1080 && frame.getPixel(1,1)==Color.WHITE,"ImageReader copy");
                check(sc.grab(sc.mark(),10)==null,"reject stale");
                sc.release();ir.close();
                check(sc.grab(-1,10)==null,"release");
                Log.i("GlassProbe","DONE");
            } catch(Throwable t){ Log.e("GlassProbe","FAIL",t); }
            runOnUiThread(this::finish);
        }).start();
    }
}
