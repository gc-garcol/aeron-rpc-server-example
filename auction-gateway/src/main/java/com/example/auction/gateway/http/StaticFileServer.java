package com.example.auction.gateway.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * Serves the static FE from the classpath with the JDK's built-in HTTP server.
 * Only GET/HEAD; paths containing ".." are refused.
 */
public final class StaticFileServer implements AutoCloseable
{
    private static final Logger LOG = LoggerFactory.getLogger(StaticFileServer.class);
    private static final Map<String, String> CONTENT_TYPES = Map.of(
        "html", "text/html; charset=utf-8",
        "js", "text/javascript; charset=utf-8",
        "mjs", "text/javascript; charset=utf-8",
        "css", "text/css; charset=utf-8",
        "json", "application/json",
        "svg", "image/svg+xml",
        "png", "image/png",
        "ico", "image/x-icon");

    private final HttpServer server;
    private final String classpathRoot;

    private StaticFileServer(final HttpServer server, final String classpathRoot)
    {
        this.server = server;
        this.classpathRoot = classpathRoot;
    }

    public static StaticFileServer start(final int port, final String classpathRoot)
    {
        try
        {
            final HttpServer httpServer = HttpServer.create(new InetSocketAddress(port), 0);
            final StaticFileServer staticServer = new StaticFileServer(httpServer, classpathRoot);
            httpServer.createContext("/", staticServer::handle);
            httpServer.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            httpServer.start();
            LOG.info("FE served at http://localhost:{}/", httpServer.getAddress().getPort());
            return staticServer;
        }
        catch (final IOException ex)
        {
            throw new UncheckedIOException("cannot start HTTP server on port " + port, ex);
        }
    }

    public int port()
    {
        return server.getAddress().getPort();
    }

    @Override
    public void close()
    {
        server.stop(0);
    }

    private void handle(final HttpExchange exchange) throws IOException
    {
        try (exchange)
        {
            final String method = exchange.getRequestMethod();
            if (!"GET".equals(method) && !"HEAD".equals(method))
            {
                send(exchange, 405, "text/plain; charset=utf-8", "method not allowed".getBytes(StandardCharsets.UTF_8));
                return;
            }
            String path = exchange.getRequestURI().getPath();
            if (path == null || path.contains("..") || path.contains("\\"))
            {
                notFound(exchange);
                return;
            }
            if (path.endsWith("/"))
            {
                path += "index.html";
            }
            try (InputStream in = StaticFileServer.class.getClassLoader()
                .getResourceAsStream(classpathRoot + path))
            {
                if (in == null)
                {
                    notFound(exchange);
                    return;
                }
                send(exchange, 200, contentType(path), in.readAllBytes());
            }
        }
    }

    private static String contentType(final String path)
    {
        final int dot = path.lastIndexOf('.');
        final String extension = dot < 0 ? "" : path.substring(dot + 1);
        return CONTENT_TYPES.getOrDefault(extension, "application/octet-stream");
    }

    private static void notFound(final HttpExchange exchange) throws IOException
    {
        send(exchange, 404, "text/plain; charset=utf-8", "not found".getBytes(StandardCharsets.UTF_8));
    }

    private static void send(final HttpExchange exchange, final int status, final String contentType,
        final byte[] body) throws IOException
    {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("Cache-Control", "no-cache");
        final boolean head = "HEAD".equals(exchange.getRequestMethod());
        exchange.sendResponseHeaders(status, head ? -1 : body.length);
        if (!head)
        {
            try (OutputStream out = exchange.getResponseBody())
            {
                out.write(body);
            }
        }
    }
}
