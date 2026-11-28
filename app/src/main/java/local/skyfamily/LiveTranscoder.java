package local.skyfamily;

import android.content.Context;
import android.util.Log;
import java.io.*;
import java.net.*;
import java.util.concurrent.TimeUnit;

/** Low-latency ARMv7 FFmpeg software transcoder with a local TCP output relay. */
final class LiveTranscoder implements Closeable {
    private static final String TAG = "LegacyDashTranscode";
    private final Process process;
    private final ServerSocket server;
    private final String outputUrl;
    private final Thread relay;

    private LiveTranscoder(Process process, ServerSocket server, String outputUrl, Thread relay) {
        this.process = process;
        this.server = server;
        this.outputUrl = outputUrl;
        this.relay = relay;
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

        ServerSocket server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 1);
        String url = "tcp://127.0.0.1:" + server.getLocalPort();
        File log = new File(context.getCacheDir(), "live-transcode.log");
        ProcessBuilder builder = new ProcessBuilder(
            binary.getAbsolutePath(), "-hide_banner", "-loglevel", "warning", "-nostdin",
            "-i", source, "-map", "0:v:0?", "-map", "0:a:0?",
            "-vf", "scale=w='min(854,iw)':h=-2:force_original_aspect_ratio=decrease",
            "-c:v", "libx264", "-preset", "ultrafast", "-tune", "zerolatency",
            "-profile:v", "baseline", "-level", "3.0", "-pix_fmt", "yuv420p",
            "-r", "24", "-b:v", "900k", "-maxrate", "1100k", "-bufsize", "1800k",
            "-c:a", "aac", "-b:a", "96k", "-ac", "2", "-ar", "44100",
            "-f", "mpegts", "pipe:1"
        );
        builder.redirectError(ProcessBuilder.Redirect.appendTo(log));
        Process process;
        try {
            process = builder.start();
        } catch (IOException error) {
            try { server.close(); } catch (Exception ignored) {}
            throw error;
        }

        Thread relay = new Thread(() -> {
            try (Socket client = server.accept();
                 InputStream input = new BufferedInputStream(process.getInputStream());
                 OutputStream output = new BufferedOutputStream(client.getOutputStream())) {
                client.setTcpNoDelay(true);
                byte[] buffer = new byte[32768];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    output.write(buffer, 0, count);
                    output.flush();
                }
            } catch (IOException error) {
                if (process.isAlive()) Log.w(TAG, "Transcode relay ended: " + error.getClass().getSimpleName());
            }
        }, "LegacyDashTranscodeRelay");
        relay.setDaemon(true);
        relay.start();

        try { Thread.sleep(150); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        if (!process.isAlive()) {
            String detail = "FFmpeg exited before starting";
            try (BufferedReader reader = new BufferedReader(new FileReader(log))) {
                String line, last = "";
                while ((line = reader.readLine()) != null) last = line;
                if (!last.isEmpty()) detail += ": " + last;
            } catch (Exception ignored) {}
            try { server.close(); } catch (Exception ignored) {}
            throw new IOException(detail);
        }
        Log.i(TAG, "Live H.264/AAC transcode started on " + url);
        return new LiveTranscoder(process, server, url, relay);
    }

    String getOutputUrl() { return outputUrl; }

    public void close() {
        try { server.close(); } catch (Exception ignored) {}
        if (process.isAlive()) {
            process.destroy();
            try {
                if (!process.waitFor(1200, TimeUnit.MILLISECONDS)) process.destroyForcibly();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
            }
        }
        relay.interrupt();
    }
}
