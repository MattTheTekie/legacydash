package local.skyfamily;

import android.content.Context;
import android.util.Log;
import java.io.*;
import java.net.*;
import java.util.concurrent.TimeUnit;

/** Low-latency ARMv7 FFmpeg software transcoder. */
final class LiveTranscoder implements Closeable {
    private static final String TAG = "LegacyDashTranscode";
    private final Process process;
    private final String outputUrl;

    private LiveTranscoder(Process process, String outputUrl) {
        this.process = process;
        this.outputUrl = outputUrl;
    }

    static LiveTranscoder start(Context context, String source) throws IOException {
        if (source == null || source.trim().isEmpty()) throw new IOException("Missing transcode source");
        File binary = new File(context.getFilesDir(), "ffmpeg-armv7");
        if (!binary.isFile() || !binary.canExecute()) {
            try (InputStream in = context.getAssets().open("ffmpeg-armv7");
                 OutputStream out = new FileOutputStream(binary)) {
                byte[] buffer = new byte[32768];
                int count;
                while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            }
            if (!binary.setExecutable(true, true) && !binary.canExecute())
                throw new IOException("Cannot make FFmpeg executable");
        }
        int port;
        try (ServerSocket reserve = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = reserve.getLocalPort();
        }
        String url = "tcp://127.0.0.1:" + port;
        File log = new File(context.getCacheDir(), "live-transcode.log");
        ProcessBuilder builder = new ProcessBuilder(
            binary.getAbsolutePath(), "-hide_banner", "-loglevel", "warning", "-nostdin",
            "-i", source, "-map", "0:v:0?", "-map", "0:a:0?",
            "-vf", "scale=w='min(854,iw)':h=-2:force_original_aspect_ratio=decrease",
            "-c:v", "libx264", "-preset", "ultrafast", "-tune", "zerolatency",
            "-profile:v", "baseline", "-level", "3.0", "-pix_fmt", "yuv420p",
            "-r", "24", "-b:v", "900k", "-maxrate", "1100k", "-bufsize", "1800k",
            "-c:a", "aac", "-b:a", "96k", "-ac", "2", "-ar", "44100",
            "-f", "mpegts", url + "?listen=1"
        );
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo(log));
        Process process = builder.start();
        try { Thread.sleep(250); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        if (!process.isAlive()) {
            String detail = "FFmpeg exited before starting";
            try (BufferedReader reader = new BufferedReader(new FileReader(log))) {
                String line, last = "";
                while ((line = reader.readLine()) != null) last = line;
                if (!last.isEmpty()) detail += ": " + last;
            } catch (Exception ignored) {}
            throw new IOException(detail);
        }
        Log.i(TAG, "Live H.264/AAC transcode started on " + url);
        return new LiveTranscoder(process, url);
    }

    String getOutputUrl() { return outputUrl; }

    public void close() {
        if (process.isAlive()) {
            process.destroy();
            try {
                if (!process.waitFor(1200, TimeUnit.MILLISECONDS)) process.destroyForcibly();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
            }
        }
    }
}
