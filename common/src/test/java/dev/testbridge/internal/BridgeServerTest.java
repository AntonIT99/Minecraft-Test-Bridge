package dev.testbridge.internal;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BridgeServerTest
{
    private BridgeServer server;

    @BeforeEach
    void start() throws IOException
    {
        server = BridgeServer.start(0, "Test", exchange -> BridgeServer.secretMatches(exchange.getRequestHeaders().getFirst("Authorization"), "secret"),
            Map.of("/ok", exchange -> HttpSupport.respond(exchange, 200, "{}"), "/busy", exchange ->
            {
                throw new BridgeException(504, "busy");
            }, "/broken", exchange ->
            {
                throw new IllegalStateException("broken");
            }));
    }

    @AfterEach
    void stop()
    {
        server.stop();
    }

    @Test
    void onlyAuthorizedRequestsAreServed() throws Exception
    {
        assertEquals(401, status("/ok", null));
        assertEquals(401, status("/ok", "wrong"));
        assertEquals(200, status("/ok", "secret"));
    }

    @Test
    void pathsMatchExactly() throws Exception
    {
        assertEquals(404, status("/okay", "secret"));
        assertEquals(404, status("/ok/more", "secret"));
    }

    @Test
    void failuresCarryTheirStatus() throws Exception
    {
        assertEquals(504, status("/busy", "secret"));
        assertEquals(500, status("/broken", "secret"));
    }

    @Test
    void onlyLocalHostNamesAreServed()
    {
        assertTrue(BridgeServer.hostIsLocal("127.0.0.1:9876"));
        assertTrue(BridgeServer.hostIsLocal("localhost"));
        assertTrue(BridgeServer.hostIsLocal("[::1]:9876"));
        assertFalse(BridgeServer.hostIsLocal("example.com:9876"));
        assertFalse(BridgeServer.hostIsLocal("127.example.com"));
    }

    @Test
    void onlyLocalPagesAreServed()
    {
        assertTrue(BridgeServer.originIsLocal(null));
        assertTrue(BridgeServer.originIsLocal("http://localhost:3000"));
        assertFalse(BridgeServer.originIsLocal("https://example.com"));
        assertFalse(BridgeServer.originIsLocal("null"));
    }

    private int status(String path, String authorization) throws Exception
    {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path));
        if (authorization != null)
            request.header("Authorization", authorization);
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString()).statusCode();
    }
}
