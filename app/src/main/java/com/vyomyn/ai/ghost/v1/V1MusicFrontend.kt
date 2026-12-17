package com.vyomyn.ai.ghost.v1

import com.vyomyn.ai.ghost.beat.BeatSync
import java.io.File
import kotlin.math.*

/** Candidate V1 frontend. Explicit Librosa 0.11 spectral convention; the original
 * V5 beat tracker, resampler and MFCC normalization are not recovered.
 * Runs entirely in Kotlin, only on a single worker. No music content leaves device.
 */
internal object V1MusicFrontend {
    const val RATE=22050
    const val FFT=2048
    const val HOP=512
    const val MAX_SECONDS=720
    const val SCHEMA="ghost.v1.audio-frontend-candidate/1"
    private const val MEL=128
    data class Frame(val chroma:DoubleArray,val mfcc:DoubleArray,val rms:Double)
    data class Spectral(val frames:List<Frame>,val onset:DoubleArray)
    data class Analysis(val features:V1MusicFeatures,val bpm:Double,val beatFrames:IntArray)

    /** File-backed source with two reusable pages, rational centered FIR conversion.
     * Output samples are evaluated once as the STFT window advances.
     */
    private class MonoSource(private val pcm:V1FloatPcm) {
        private val buffers=Array(2){FloatArray(8192*2)}
        private val pages=longArrayOf(-1,-1)
        private var next=0
        private val taps=64
        private val kernel=Array(147) { phase ->
            val w=DoubleArray(taps) { j ->
                val x=j-taps/2+1-phase/147.0
                val angle=.44*PI*x
                val sinc=if(abs(angle)<1e-12) .44 else .44*sin(angle)/angle
                sinc*(.42+.5*cos(2*PI*x/taps)+.08*cos(4*PI*x/taps))
            }
            val sum=w.sum()
            DoubleArray(taps){w[it]/sum}
        }
        private fun at(i:Long):Double {
            if(i<0||i>=pcm.frames) return 0.0
            val page=i/8192
            var slot=pages.indexOf(page)
            if(slot<0) {
                slot=next;next=1-next
                pcm.read(page*8192,8192,buffers[slot]);pages[slot]=page
            }
            val p=(i%8192).toInt()*2
            return (buffers[slot][p].toDouble()+buffers[slot][p+1])/2
        }
        fun sample(i:Int):Double {
            val n=i.toLong()*320
            val position=n/147
            val w=kernel[(n%147).toInt()]
            var sum=0.0
            for(j in w.indices) sum+=w[j]*at(position+j-taps/2+1)
            return sum
        }
    }
    private data class Band(val first:Int,val weights:DoubleArray)
    private val melBank:Array<Band> = run {
        val logStep=ln(6.4)/27
        fun hz(m:Double)=if(m<15) m*(200.0/3) else 1000*exp(logStep*(m-15))
        val end=15+ln((RATE/2.0)/1000)/logStep
        val edges=DoubleArray(MEL+2){hz(end*it/(MEL+1))}
        Array(MEL){i->
            val l=edges[i];val c=edges[i+1];val r=edges[i+2]
            val first=ceil(l*FFT/RATE).toInt()
            val last=minOf(FFT/2,floor(r*FFT/RATE).toInt())
            Band(first,DoubleArray(maxOf(0,last-first+1)){j->
                val f=(first+j)*RATE.toDouble()/FFT
                (maxOf(0.0,minOf((f-l)/(c-l),(r-f)/(r-c)))*2/(r-l)).toFloat().toDouble()
            })
        }
    }
    private val chromaBank:Array<DoubleArray> = run {
        fun pitch(k:Int)=12*ln(k*RATE.toDouble()/FFT/27.5)/ln(2.0)
        val bins=DoubleArray(FFT/2+2){if(it==0)pitch(1)-18 else pitch(it)}
        Array(FFT/2+1){k->
            val width=maxOf(1.0,bins[k+1]-bins[k])
            val values=DoubleArray(12){c->
                val d=(bins[k]-(c+3)%12+126)%12-6
                exp(-.5*(2*d/width).pow(2))
            }
            val norm=sqrt(values.sumOf{it*it})
            val scale=exp(-.5*((bins[k]/12-5)/2).pow(2))
            DoubleArray(12){(values[it]*scale/norm).toFloat().toDouble()}
        }
    }
    private val dct=Array(12){k->DoubleArray(MEL){j->
        sqrt((if(k==0)1.0 else 2.0)/MEL)*cos(PI*k*(j+.5)/MEL)
    }}
    private val window=DoubleArray(FFT){.5-.5*cos(2*PI*it/FFT)}

    /** Independent-test surface takes already resampled mono. Centered zero padding,
     * periodic Hann, power spectrum, Slaney mel, 80 dB floor, DCT-II, C-based chroma.
     */
    fun spectral(count:Int,check:()->Unit={},sample:(Int)->Double):Spectral {
        require(count in 1..RATE*MAX_SECONDS)
        val n=count/HOP+1
        val ring=DoubleArray(FFT)
        val re=DoubleArray(FFT);val im=DoubleArray(FFT);val power=DoubleArray(FFT/2+1)
        val mel=Array(n){FloatArray(MEL)}
        val chroma=Array(n){DoubleArray(12)}
        val rms=DoubleArray(n)
        var maxDb=-100.0
        for(f in 0 until n) {
            if(f%16==0)check()
            val start=f*HOP-FFT/2
            for(j in (if(f==0)0 else FFT-HOP) until FFT) {
                val at=start+j
                ring[at and (FFT-1)]=if(at in 0 until count)sample(at).also{require(it.isFinite())} else 0.0
            }
            var energy=0.0
            for(j in 0 until FFT) {
                val v=ring[(start+j) and (FFT-1)]
                energy+=v*v;re[j]=v*window[j]
            }
            rms[f]=sqrt(energy/FFT)
            im.fill(0.0);BeatSync.fft(re,im)
            for(k in power.indices) {
                val p=re[k]*re[k]+im[k]*im[k];power[k]=p
                for(c in 0..11)chroma[f][c]+=p*chromaBank[k][c]
            }
            val largest=chroma[f].maxOrNull()?:0.0
            if(largest>1e-15)for(c in 0..11)chroma[f][c]/=largest
            for((i,b) in melBank.withIndex()) {
                var sum=0.0
                for(j in b.weights.indices)sum+=power[b.first+j]*b.weights[j]
                val db=10*log10(maxOf(1e-10,sum))
                mel[f][i]=db.toFloat();maxDb=maxOf(maxDb,db)
            }
        }
        val frames=ArrayList<Frame>(n)
        val onset=DoubleArray(n)
        val previous=DoubleArray(MEL)
        for(f in 0 until n) {
            if(f%64==0)check()
            val row=DoubleArray(MEL){maxOf(maxDb-80,mel[f][it].toDouble())}
            if(f>0 && f+2<n) onset[f+2]=row.indices.sumOf{maxOf(0.0,row[it]-previous[it])}/MEL
            row.copyInto(previous)
            val mfcc=DoubleArray(12){k->row.indices.sumOf{row[it]*dct[k][it]}}
            frames+=Frame(chroma[f],mfcc,rms[f])
        }
        return Spectral(frames,onset)
    }

    /** Candidate periodicity tracker: normalized onset autocorrelation, phase search,
     * local snap, no beat claim for silence or insufficient periodic evidence.
     * This is NOT a claim of Librosa beat_track algorithm parity.
     */
    fun beats(onset:DoubleArray,check:()->Unit={}):Pair<Double,IntArray>? {
        if(onset.size<4*RATE/HOP || onset.any{!it.isFinite()||it<0})return null
        val peak=onset.maxOrNull()?:0.0
        if(peak<1e-5)return null
        val mean=onset.average()
        val z=DoubleArray(onset.size){onset[it]-mean}
        val minLag=ceil(60.0*RATE/HOP/220).toInt()
        val maxLag=floor(60.0*RATE/HOP/65).toInt()
        val correlation=DoubleArray(maxLag+2)
        for(lag in minLag-1..maxLag+1) {
            check()
            var ab=0.0;var aa=0.0;var bb=0.0
            for(i in lag until z.size) { val a=z[i];val b=z[i-lag];ab+=a*b;aa+=a*a;bb+=b*b }
            correlation[lag]=ab/maxOf(1e-12,sqrt(aa*bb))
        }
        val lag=(minLag..maxLag).maxBy {
            val bpm=60.0*RATE/HOP/it
            correlation[it]*exp(-.5*(ln(bpm/120)/ln(2.0)/.9).pow(2))
        }
        if(correlation[lag]<.18)return null
        val left=correlation[lag-1];val mid=correlation[lag];val right=correlation[lag+1]
        val denom=left-2*mid+right
        val period=lag+(if(abs(denom)<1e-9)0.0 else (.5*(left-right)/denom).coerceIn(-.5,.5))
        val radius=maxOf(1,(period*.12).roundToInt())
        fun snap(t:Double):Int {
            val k=t.roundToInt().coerceIn(onset.indices)
            return (maxOf(0,k-radius)..minOf(onset.lastIndex,k+radius)).maxBy {
                onset[it]/peak-.12*abs(it-t)/radius
            }
        }
        val phase=(0 until ceil(period*4).toInt()).maxBy { p ->
            check()
            var t=p/4.0;var sum=0.0;var n=0
            while(t<=onset.lastIndex) { val k=snap(t);sum+=onset[k]/peak-.12*abs(k-t)/radius;n++;t+=period }
            sum/maxOf(1,n)
        }/4.0
        val found=mutableListOf<Int>();var t=phase;var support=0
        while(t<=onset.lastIndex) {
            val k=snap(t)
            if(found.isEmpty()||k>found.last()) {
                found+=k
                if(onset[k]>=peak*.08)support++
            }
            t+=period
        }
        if(found.size<8||support*2<found.size)return null
        return 60.0*RATE/HOP/period to found.toIntArray()
    }

    fun analyze(file:File,check:()->Unit={}):Analysis? = V1FloatPcm(file).use { pcm ->
        if(pcm.frames<4*48000L||pcm.frames>MAX_SECONDS*48000L)return null
        val count=((pcm.frames*147+319)/320).toInt()
        val mono=MonoSource(pcm)
        val spectral=spectral(count,check,mono::sample)
        val (bpm,positions)=beats(spectral.onset,check)?:return null
        val points=positions.map { (it.toLong()*HOP*320/147.0).roundToLong() }.filter{it<pcm.frames}
        if(points.size<8)return null
        // Candidate whole-song z-score for each coefficient. Original V5 scaling is unverified.
        val mean=DoubleArray(12){k->spectral.frames.map{it.mfcc[k]}.average()}
        val std=DoubleArray(12){k->sqrt(spectral.frames.sumOf{(it.mfcc[k]-mean[k]).pow(2)}/spectral.frames.size).coerceAtLeast(1e-6)}
        val bands=ArrayList<V1BeatBand>()
        for(i in 0 until points.lastIndex) {
            check()
            val from=positions[i];val to=positions[i+1]
            val rows=spectral.frames.subList(from,to)
            val c=DoubleArray(12){k->rows.sumOf{it.chroma[k]}/rows.size}
            val f=DoubleArray(12){k->rows.sumOf{(it.mfcc[k]-mean[k])/std[k]}/rows.size}
            bands+=V1BeatBand((points[i+1]-points[i])/48000.0,c,f,rows.map{it.rms}.average())
        }
        Analysis(V1MusicFeatures(points.toLongArray(),bands),bpm,positions.copyOf(points.size))
    }
}
