package com.peter.photosift;

import java.util.*;

/** Dependency-free image descriptors. Inputs are ARGB pixels of a 64x64 thumbnail. */
final class Vision {
    static final int N = 64;
    static final double[][] COS = new double[8][32];
    static {
        for (int k=0;k<8;k++) for(int n=0;n<32;n++)
            COS[k][n]=Math.cos(Math.PI*(n+.5)*k/32);
    }
    static final class Metrics {
        long hash;
        double sharpness, mean, contrast, clipped, r,g,b, score;
    }
    static Metrics measure(int[] px, int w, int h) {
        if(px.length != N*N) throw new IllegalArgumentException("Need 64x64 pixels");
        Metrics m = new Metrics();
        double[] y = new double[px.length];
        double sum=0,sq=0,clip=0,lap=0,lapSq=0;
        for(int i=0;i<px.length;i++) {
            int r=(px[i]>>>16)&255,g=(px[i]>>>8)&255,b=px[i]&255;
            y[i]=.299*r+.587*g+.114*b; sum+=y[i];sq+=y[i]*y[i];
            m.r+=r;m.g+=g;m.b+=b;
            if(y[i]<16 || y[i]>239) clip++;
        }
        m.r/=px.length;m.g/=px.length;m.b/=px.length;
        m.mean=sum/px.length;
        m.contrast=Math.sqrt(Math.max(0,sq/px.length-m.mean*m.mean));
        m.clipped=clip/px.length;
        for(int r=1;r<N-1;r++) for(int c=1;c<N-1;c++){
            int i=r*N+c; double l=4*y[i]-y[i-1]-y[i+1]-y[i-N]-y[i+N];
            lap+=l;lapSq+=l*l;
        }
        int count=(N-2)*(N-2);
        m.sharpness=Math.max(0,lapSq/count-Math.pow(lap/count,2));
        double[][] a=new double[32][32], tmp=new double[32][8];
        for(int r=0;r<32;r++) for(int c=0;c<32;c++){
            int i=r*2*N+c*2; a[r][c]=(y[i]+y[i+1]+y[i+N]+y[i+N+1])/4;
        }
        for(int r=0;r<32;r++) for(int k=0;k<8;k++)
            for(int c=0;c<32;c++) tmp[r][k]+=a[r][c]*COS[k][c];
        double[] coeff=new double[63];int j=0;
        for(int v=0;v<8;v++) for(int u=0;u<8;u++){
            if(u==0 && v==0) continue;
            double s=0; for(int r=0;r<32;r++) s+=tmp[r][u]*COS[v][r];
            coeff[j++]=s*(u==0?Math.sqrt(.5):1)*(v==0?Math.sqrt(.5):1);
        }
        double[] sorted=coeff.clone();Arrays.sort(sorted);
        double med=sorted[31];
        for(int i=0;i<63;i++) if(coeff[i]>med+1e-8) m.hash|=1L<<i;
        double sharp=Math.min(1,Math.log1p(m.sharpness)/Math.log(1801));
        double exposure=Math.max(0,1-Math.abs(m.mean-128)/128);
        double detail=Math.min(1,m.contrast/55);
        double size=Math.min(1,Math.sqrt((double)Math.max(1,w)*Math.max(1,h)/12000000));
        m.score=100*(.45*sharp+.20*exposure+.15*detail+.20*size);
        return m;
    }
    static boolean close(Metrics a, Metrics b, double aspectA, double aspectB) {
        return Long.bitCount(a.hash^b.hash)<=8 &&
            Math.abs(Math.log(aspectA/aspectB))<.18 &&
            Math.abs(a.r-b.r)+Math.abs(a.g-b.g)+Math.abs(a.b-b.b)<105 &&
            a.contrast>10 && b.contrast>10;
    }
    static boolean blur(Metrics m){return m.sharpness<65 && m.contrast>12;}
    static boolean badExposure(Metrics m){return m.mean<32 || m.mean>224 || m.clipped>.82;}
    /** BK tree keeps Hamming-distance lookup local; duplicate hashes share one node. */
    static final class Index {
        static final class Node {
            final long hash; final List<Integer> ids=new ArrayList<>();
            final Map<Integer,Node> children=new HashMap<>();
            Node(long h,int id){hash=h;ids.add(id);}
        }
        Node root;
        void add(long h,int id){
            if(root==null){root=new Node(h,id);return;}
            Node n=root;
            while(true){
                int d=Long.bitCount(n.hash^h);
                if(d==0){n.ids.add(id);return;}
                Node next=n.children.get(d);
                if(next==null){n.children.put(d,new Node(h,id));return;}
                n=next;
            }
        }
        List<Integer> find(long h,int radius){
            List<Integer> result=new ArrayList<>();
            if(root==null)return result;
            ArrayDeque<Node> stack=new ArrayDeque<>();stack.push(root);
            while(!stack.isEmpty()){
                Node n=stack.pop();int d=Long.bitCount(n.hash^h);
                if(d<=radius)result.addAll(n.ids);
                for(Map.Entry<Integer,Node> e:n.children.entrySet())
                    if(e.getKey()>=d-radius && e.getKey()<=d+radius)stack.push(e.getValue());
            }
            return result;
        }
    }
}
