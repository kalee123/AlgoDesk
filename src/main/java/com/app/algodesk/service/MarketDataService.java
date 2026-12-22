package com.app.algodesk.service;

import com.app.algodesk.broker.kite.KiteTickerClient;
import com.app.algodesk.models.LiveTick;
import com.zerodhatech.kiteconnect.kitehttp.exceptions.KiteException;
import com.zerodhatech.models.Tick;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.function.Consumer;

// Live market data: owns the ticker's lifecycle and hands each tick to whoever is listening (observer pattern).
// A token is subscribed on Kite when its first listener arrives and unsubscribed when the last one leaves.
@Service
public class MarketDataService {

    private static final Logger log = LoggerFactory.getLogger(MarketDataService.class);

    private final KiteTickerClient kiteTickerClient;
    // token -> listeners; CopyOnWrite so the ticker thread can loop while browsers come and go
    private final Map<Long, Set<Consumer<LiveTick>>> listeners = new ConcurrentHashMap<>();

    public MarketDataService(KiteTickerClient kiteTickerClient) {
        this.kiteTickerClient = kiteTickerClient;
    }

    public void start(String accessToken) {
        try {
            kiteTickerClient.start(accessToken, this::onTick);
        } catch (KiteException e) {
            // Live data is optional; the rest of the app keeps working without it
            // (KiteException extends Throwable, not Exception, so it needs its own catch)
            log.warn("Could not start live market data: {}", e.message);
        } catch (Exception e) {
            log.warn("Could not start live market data: {}", e.getMessage());
        }
    }

    public void stop() {
        kiteTickerClient.stop();
    }

    // Start listening to one instrument; run the returned handle to stop.
    // accessToken starts the ticker if it isn't running (e.g. the app restarted after login).
    public synchronized Runnable listen(long instrumentToken, Consumer<LiveTick> listener, String accessToken) {
        if (!kiteTickerClient.isRunning()) {
            start(accessToken);
        }
        listeners.computeIfAbsent(instrumentToken, t -> new CopyOnWriteArraySet<>()).add(listener);
        kiteTickerClient.subscribe(List.of(instrumentToken));
        return () -> removeListener(instrumentToken, listener);
    }

    private synchronized void removeListener(long instrumentToken, Consumer<LiveTick> listener) {
        Set<Consumer<LiveTick>> set = listeners.get(instrumentToken);
        if (set == null || !set.remove(listener)) {
            return;   // already removed (completion, timeout and error can all fire)
        }
        if (set.isEmpty()) {
            listeners.remove(instrumentToken);
            kiteTickerClient.unsubscribe(List.of(instrumentToken));
        }
    }

    // Runs on the Kite SDK's thread: keep it quick, and never let one listener break the others
    private void onTick(Tick tick) {
        Set<Consumer<LiveTick>> set = listeners.get(tick.getInstrumentToken());
        if (set == null) {
            return;
        }
        LiveTick live = toLiveTick(tick);
        for (Consumer<LiveTick> listener : set) {
            try {
                listener.accept(live);
            } catch (RuntimeException e) {
                log.debug("Listener failed for token {}: {}", tick.getInstrumentToken(), e.getMessage());
            }
        }
    }

    // The one place that knows Kite's Tick
    static LiveTick toLiveTick(Tick tick) {
        Date time = tick.getTickTimestamp() != null ? tick.getTickTimestamp() : tick.getLastTradedTime();
        long epochSeconds = time != null ? time.getTime() / 1000 : System.currentTimeMillis() / 1000;
        return new LiveTick(tick.getInstrumentToken(), tick.getLastTradedPrice(), tick.getVolumeTradedToday(),
                epochSeconds);
    }
}
