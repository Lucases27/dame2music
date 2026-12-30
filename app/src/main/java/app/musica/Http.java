package app.musica;

import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;

import org.schabi.newpipe.extractor.localization.ContentCountry;
import org.schabi.newpipe.extractor.localization.Localization;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Red para NewPipeExtractor con lo que ya trae Android, sin OkHttp. */
final class Http extends Downloader {
    static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0";
    private static boolean ready;

    static synchronized void init() {
        if (!ready) {
            // Sugerencias y resultados en el idioma y país del teléfono
            Locale here = Locale.getDefault();
            NewPipe.init(new Http(), Localization.fromLocale(here),
                    new ContentCountry(here.getCountry().length() == 2 ? here.getCountry() : "US"));
            ready = true;
        }
    }

    static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", UA);
        return c;
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        return out.toByteArray();
    }

    @Override
    public Response execute(Request r) throws IOException, ReCaptchaException {
        HttpURLConnection c = open(r.url());
        try {
            c.setRequestMethod(r.httpMethod());
            for (Map.Entry<String, List<String>> h : r.headers().entrySet()) {
                c.setRequestProperty(h.getKey(), String.join("; ", h.getValue()));
            }
            if (r.dataToSend() != null) {
                c.setDoOutput(true);
                try (OutputStream out = c.getOutputStream()) {
                    out.write(r.dataToSend());
                }
            }
            int code = c.getResponseCode();
            if (code == 429) throw new ReCaptchaException("YouTube pide verificación", r.url());
            String body = "";
            try (InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream()) {
                if (in != null) body = new String(readAll(in), "UTF-8");
            }
            Map<String, List<String>> headers = new HashMap<>(c.getHeaderFields());
            headers.remove(null);
            return new Response(code, c.getResponseMessage(), headers, body, c.getURL().toString());
        } finally {
            c.disconnect();
        }
    }
}
