package com.peter.photosift;
import java.util.*;
public class VisionTest {
    static void check(boolean b,String msg){if(!b)throw new AssertionError(msg);}
    public static void main(String[] args){
        int[] pixels=new int[64*64], shifted=new int[64*64], smooth=new int[64*64], black=new int[64*64];
        for(int y=0;y<64;y++)for(int x=0;x<64;x++){
            int v=40+((x/8+y/8)%2)*140+((x*3+y*5)%30);
            pixels[y*64+x]=0xff000000|v*0x010101;
            shifted[y*64+x]=0xff000000|(v+8)*0x010101;
            int q=70+x*2;smooth[y*64+x]=0xff000000|q*0x010101;
            black[y*64+x]=0xff000000;
        }
        Vision.Metrics a=Vision.measure(pixels,4000,3000),b=Vision.measure(shifted,4000,3000);
        Vision.Metrics c=Vision.measure(smooth,4000,3000),d=Vision.measure(black,4000,3000);
        check(Long.bitCount(a.hash^b.hash)<=8,"brightness variation");
        check(Vision.close(a,b,4.0/3,4.0/3),"near match");
        check(!Vision.close(a,b,4.0/3,3.0/4),"aspect filter");
        check(a.sharpness>c.sharpness,"sharpness ordering");
        check(Vision.blur(c),"smooth gradient blur candidate");
        check(Vision.badExposure(d),"black exposure");
        check(a.score>=0&&a.score<=100,"score bounds");
        Vision.Index index=new Vision.Index();Random r=new Random(21);long[] hashes=new long[1500];
        for(int i=0;i<hashes.length;i++){hashes[i]=r.nextLong();index.add(hashes[i],i);}
        for(int i=0;i<100;i++){
            long q=hashes[i]^15L;Set<Integer> found=new HashSet<>(index.find(q,8));
            for(int j=0;j<hashes.length;j++)check(found.contains(j)==(Long.bitCount(q^hashes[j])<=8),"index parity");
        }
        System.out.println("PASS: image metrics, near-match filter, exposure, blur, and BK-tree against brute force.");
    }
}
