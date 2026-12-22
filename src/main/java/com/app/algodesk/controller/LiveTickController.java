package com.app.algodesk.controller;

import com.app.algodesk.authentication.RqInfo;
import com.app.algodesk.models.LiveTick;
import com.app.algodesk.service.InstrumentService;
import com.app.algodesk.service.MarketDataService;
import org.json.JSONObject;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;

// Live prices pushed to the browser with Server-Sent Events: one long HTTP response, one "tick" event per update.
// The browser's EventSource reconnects by itself when the stream ends (timeout, network drop, server restart).
@RestController
public class LiveTickController {

    private static final long STREAM_TIMEOUT_MS = 30 * 60 * 1000;   // then the browser reconnects

    private final InstrumentService instrumentService;
    private final MarketDataService marketDataService;
    private final RqInfo rqInfo;

    public LiveTickController(InstrumentService instrumentService, MarketDataService marketDataService, RqInfo rqInfo) {
        this.instrumentService = instrumentService;
        this.marketDataService = marketDataService;
        this.rqInfo = rqInfo;
    }

    // GET /api/live/NSE/RELIANCE -> event: tick  data: {"t": 1766132700, "ltp": 2945.1, "vol": 1234567}
    @GetMapping(value = "/api/live/{exchange}/{symbol}", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter live(@PathVariable String exchange, @PathVariable String symbol) throws IOException {
        long token = instrumentService.getInstrumentToken(exchange, symbol);   // 404 if unknown
        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MS);

        AtomicReference<Runnable> stop = new AtomicReference<>(() -> { });
        stop.set(marketDataService.listen(token, tick -> send(emitter, tick, stop.get()), rqInfo.getAccessToken()));
        emitter.onCompletion(() -> stop.get().run());
        emitter.onTimeout(() -> stop.get().run());
        emitter.onError(e -> stop.get().run());

        // Lets the page show "connected" before the first tick (none arrive outside market hours)
        emitter.send(SseEmitter.event().name("ready").data("{}"));
        return emitter;
    }

    // Runs on the ticker thread. A failed send means the browser has gone: stop listening.
    private static void send(SseEmitter emitter, LiveTick tick, Runnable stop) {
        try {
            emitter.send(SseEmitter.event().name("tick").data(new JSONObject()
                    .put("t", tick.time())
                    .put("ltp", tick.ltp())
                    .put("vol", tick.volumeToday())
                    .toString()));
        } catch (IOException | IllegalStateException e) {
            stop.run();
            emitter.completeWithError(e);
        }
    }
}
