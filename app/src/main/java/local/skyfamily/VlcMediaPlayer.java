package local.skyfamily;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;
import android.view.SurfaceHolder;
import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.interfaces.IVLCVout;
import java.util.ArrayList;
import java.util.Map;

/** Small MediaPlayer-compatible adapter backed by the official VideoLAN LibVLC engine. */
final class VlcMediaPlayer {
    static final int MEDIA_INFO_BUFFERING_START = 701;
    static final int MEDIA_INFO_BUFFERING_END = 702;
    static final int MEDIA_INFO_NOT_SEEKABLE = 801;

    interface OnPreparedListener { void onPrepared(VlcMediaPlayer player); }
    interface OnCompletionListener { void onCompletion(VlcMediaPlayer player); }
    interface OnErrorListener { boolean onError(VlcMediaPlayer player, int what, int extra); }
    interface OnInfoListener { boolean onInfo(VlcMediaPlayer player, int what, int extra); }
    interface OnSeekCompleteListener { void onSeekComplete(VlcMediaPlayer player); }
    interface OnVideoSizeChangedListener { void onVideoSizeChanged(VlcMediaPlayer player, int width, int height); }
    interface OnVideoOutputListener { void onVideoOutputChanged(VlcMediaPlayer player, boolean present); }

    private final LibVLC libVLC;
    private final MediaPlayer player;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Media currentMedia;
    private String source;
    private boolean prepared;
    private boolean released;
    private int networkCachingMs = 1000;
    private boolean preferHardwareDecoder;
    private int windowWidth;
    private int windowHeight;
    private int videoWidth;
    private int videoHeight;
    private volatile long pendingSeekTime = -1;
    private final Runnable seekFallback = () -> completeSeek();
    private int trackProbeCount;
    private final Runnable trackProbe = new Runnable() {
        @Override public void run() {
            if (released) return;
            updateVideoTrackInfo();
            applyVideoFit();
            if ((videoWidth <= 0 || videoHeight <= 0) && trackProbeCount++ < 60) {
                main.postDelayed(this, 250);
            }
        }
    };
    private OnPreparedListener preparedListener;
    private OnCompletionListener completionListener;
    private OnErrorListener errorListener;
    private OnInfoListener infoListener;
    private OnSeekCompleteListener seekListener;
    private OnVideoSizeChangedListener sizeListener;
    private OnVideoOutputListener videoOutputListener;

    VlcMediaPlayer(Context context) {
        ArrayList<String> options = new ArrayList<>();
        options.add("--no-video-title-show");
        options.add("--network-caching=5000");
        options.add("--file-caching=300");
        options.add("--no-sub-autodetect-file");
        libVLC = new LibVLC(context.getApplicationContext(), options);
        player = new MediaPlayer(libVLC);
        player.setEventListener(this::onVlcEvent);
    }

    private void onVlcEvent(MediaPlayer.Event event) {
        final int type = event.type;
        if (type == MediaPlayer.Event.Playing) {
            main.post(() -> {
                if (released) return;
                trackProbeCount = 0;
                main.removeCallbacks(trackProbe);
                updateVideoTrackInfo();
                applyVideoFit();
                main.post(trackProbe);
                if (!prepared) {
                    prepared = true;
                    if (preparedListener != null) preparedListener.onPrepared(this);
                }
            });
        } else if (type == MediaPlayer.Event.EndReached) {
            main.post(() -> { if (!released && completionListener != null) completionListener.onCompletion(this); });
        } else if (type == MediaPlayer.Event.EncounteredError) {
            main.post(() -> { if (!released && errorListener != null) errorListener.onError(this, 1, -1010); });
        } else if (type == MediaPlayer.Event.Buffering) {
            final int percent = Math.round(event.getBuffering());
            main.post(() -> {
                if (released || infoListener == null) return;
                infoListener.onInfo(this, percent >= 100 ? MEDIA_INFO_BUFFERING_END : MEDIA_INFO_BUFFERING_START, percent);
            });
        } else if (type == MediaPlayer.Event.SeekableChanged) {
            if (!event.getSeekable()) main.post(() -> {
                if (!released && infoListener != null) infoListener.onInfo(this, MEDIA_INFO_NOT_SEEKABLE, 0);
            });
        } else if (type == MediaPlayer.Event.TimeChanged) {
            final long time = event.getTimeChanged();
            if (pendingSeekTime >= 0 && Math.abs(time - pendingSeekTime) < 1800) main.post(this::completeSeek);
        } else if (type == MediaPlayer.Event.Vout) {
            final int count = event.getVoutCount();
            main.post(() -> {
                if (released) return;
                if (videoOutputListener != null) videoOutputListener.onVideoOutputChanged(this, count > 0);
                if (count > 0) {
                    updateVideoTrackInfo();
                    applyVideoFit();
                } else {
                    videoWidth = videoHeight = 0;
                    if (sizeListener != null) sizeListener.onVideoSizeChanged(this, 0, 0);
                }
            });
        }
    }

    private void updateVideoTrackInfo() {
        try {
            Media.VideoTrack track = player.getCurrentVideoTrack();
            if (track == null || track.width <= 0 || track.height <= 0) return;
            int width = track.width;
            int height = track.height;
            // Phone videos are often stored landscape-sized with a 90/270 degree
            // display transform. LibVLC exposes that transform as Left*/Right*.
            boolean quarterTurn = track.orientation == Media.VideoTrack.Orientation.LeftTop
                    || track.orientation == Media.VideoTrack.Orientation.LeftBottom
                    || track.orientation == Media.VideoTrack.Orientation.RightTop
                    || track.orientation == Media.VideoTrack.Orientation.RightBottom;
            if (quarterTurn) {
                int swap = width;
                width = height;
                height = swap;
            }
            if (track.sarNum > 0 && track.sarDen > 0 && track.sarNum != track.sarDen) {
                width = Math.max(1, Math.round(width * (float) track.sarNum / track.sarDen));
            }
            if (width != videoWidth || height != videoHeight) {
                videoWidth = width;
                videoHeight = height;
                if (sizeListener != null) sizeListener.onVideoSizeChanged(this, width, height);
            }
        } catch (Exception ignored) { }
    }

    private void applyVideoFit() {
        try {
            player.setAspectRatio(null);
            player.setScale(0f);
        } catch (Exception ignored) { }
    }

    void setSurface(Surface surface) {
        IVLCVout out = player.getVLCVout();
        if (out.areViewsAttached()) out.detachViews();
        windowWidth = windowHeight = 0;
        if (surface == null || !surface.isValid()) return;
        out.setVideoSurface(surface, null);
        out.attachViews();
        player.setAspectRatio(null);
        player.setScale(0f);
    }

    void setDisplay(SurfaceHolder holder) {
        IVLCVout out = player.getVLCVout();
        if (out.areViewsAttached()) out.detachViews();
        windowWidth = windowHeight = 0;
        if (holder == null || !holder.getSurface().isValid()) return;
        out.setVideoSurface(holder.getSurface(), holder);
        out.attachViews();
        player.setAspectRatio(null);
        player.setScale(0f);
    }

    void setWindowSize(int width, int height) {
        if (released || width <= 0 || height <= 0) return;
        if (width == windowWidth && height == windowHeight) return;
        player.getVLCVout().setWindowSize(width, height);
        // Keep VLC in fit mode: preserve the video's display aspect ratio and letterbox.
        player.setAspectRatio(null);
        player.setScale(0f);
        windowWidth = width;
        windowHeight = height;
    }

    void setNetworkCaching(int milliseconds) { networkCachingMs = Math.max(1000, Math.min(8000, milliseconds)); }
    void setPreferHardwareDecoder(boolean enabled) { preferHardwareDecoder = enabled; }

    void setWakeMode(Context context, int mode) { }
    void setScreenOnWhilePlaying(boolean enabled) { }

    void setDataSource(String value) { source = value; }
    void setDataSource(String value, Map<String, String> headers) { source = value; }

    void prepareAsync() {
        if (released) throw new IllegalStateException("VLC player released");
        if (source == null || source.length() == 0) throw new IllegalStateException("No media source");
        prepared = false;
        videoWidth = videoHeight = 0;
        currentMedia = new Media(libVLC, Uri.parse(source));
        currentMedia.addOption(":network-caching=" + networkCachingMs);
        currentMedia.addOption(":http-reconnect");
        currentMedia.addOption(preferHardwareDecoder ? ":avcodec-hw=any" : ":avcodec-hw=none");
        player.setMedia(currentMedia);
        currentMedia.release();
        currentMedia = null;
        player.play();
    }

    void start() { if (!released) player.play(); }
    void pause() { if (!released) player.pause(); }
    void stop() { if (!released) player.stop(); }
    void reset() {
        if (!released) {
            player.stop();
            prepared = false;
            source = null;
            videoWidth = videoHeight = 0;
        }
    }
    void release() {
        if (released) return;
        released = true;
        main.removeCallbacks(seekFallback);
        main.removeCallbacks(trackProbe);
        pendingSeekTime = -1;
        try { player.stop(); } catch (Exception ignored) { }
        try { player.getVLCVout().detachViews(); } catch (Exception ignored) { }
        try { player.setEventListener(null); } catch (Exception ignored) { }
        try { player.release(); } catch (Exception ignored) { }
        try { libVLC.release(); } catch (Exception ignored) { }
    }
    void seekTo(int positionMs) {
        if (released) return;
        pendingSeekTime = Math.max(0, positionMs);
        main.removeCallbacks(seekFallback);
        player.setTime(pendingSeekTime);
        main.postDelayed(seekFallback, 3500);
    }
    private void completeSeek() {
        if (pendingSeekTime < 0) return;
        pendingSeekTime = -1;
        main.removeCallbacks(seekFallback);
        if (!released && seekListener != null) seekListener.onSeekComplete(this);
    }
    int getCurrentPosition() { return released ? 0 : (int)Math.max(0, player.getTime()); }
    int getDuration() { return released ? 0 : (int)Math.max(0, player.getLength()); }
    int getVideoWidth() { return videoWidth; }
    int getVideoHeight() { return videoHeight; }
    boolean isPlaying() { return !released && player.isPlaying(); }
    void setVolume(float left, float right) { if (!released) player.setVolume(Math.max(0, Math.min(100, Math.round((left + right) * 50f)))); }

    void setOnPreparedListener(OnPreparedListener listener) { preparedListener = listener; }
    void setOnCompletionListener(OnCompletionListener listener) { completionListener = listener; }
    void setOnErrorListener(OnErrorListener listener) { errorListener = listener; }
    void setOnInfoListener(OnInfoListener listener) { infoListener = listener; }
    void setOnSeekCompleteListener(OnSeekCompleteListener listener) { seekListener = listener; }
    void setOnVideoSizeChangedListener(OnVideoSizeChangedListener listener) { sizeListener = listener; }
    void setOnVideoOutputListener(OnVideoOutputListener listener) { videoOutputListener = listener; }
}
