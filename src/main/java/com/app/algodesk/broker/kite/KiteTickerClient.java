package com.app.algodesk.broker.kite;

import com.zerodhatech.kiteconnect.kitehttp.exceptions.KiteException;
import com.zerodhatech.models.Tick;
import com.zerodhatech.ticker.KiteTicker;
import com.zerodhatech.ticker.OnError;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

// Wraps Kite's WebSocket. One connection for the whole app; start() replaces any existing one.
// Instruments are subscribed on demand. The wanted set is remembered, so a reconnect subscribes them again.
@Component
public class KiteTickerClient {

    private static final Logger log = LoggerFactory.getLogger(KiteTickerClient.class);

    private final KiteProperties props;
    private final Set<Long> tokens = ConcurrentHashMap.newKeySet();
    private KiteTicker ticker;

    public KiteTickerClient(KiteProperties props) {
        this.props = props;
    }

    public synchronized boolean isRunning() {
        return ticker != null;
    }

    public synchronized void start(String accessToken, Consumer<Tick> onTick) throws KiteException {
        stop();

        KiteTicker newTicker = new KiteTicker(accessToken, props.getApiKey());

        // Runs on the SDK's thread after every (re)connect: subscribe whatever is wanted right now
        newTicker.setOnConnectedListener(() -> {
            ArrayList<Long> wanted = new ArrayList<>(tokens);
            log.info("Ticker connected, subscribing to {}", wanted);
            if (!wanted.isEmpty()) {
                newTicker.subscribe(wanted);
                newTicker.setMode(wanted, KiteTicker.modeFull);
            }
        });
        newTicker.setOnDisconnectedListener(() -> log.info("Ticker disconnected"));
        newTicker.setOnTickerArrivalListener(ticks -> ticks.forEach(onTick));
        newTicker.setOnErrorListener(new OnError() {
            @Override
            public void onError(Exception e) {
                log.warn("Ticker error: {}", e.getMessage());
            }

            @Override
            public void onError(KiteException e) {
                log.warn("Ticker error: {}", e.message);
            }

            @Override
            public void onError(String error) {
                log.warn("Ticker error: {}", error);
            }
        });

        newTicker.setTryReconnection(true);
        newTicker.setMaximumRetries(10);
        newTicker.setMaximumRetryInterval(30);
        newTicker.connect();
        ticker = newTicker;
    }

    // Safe to call before the socket is open: the connect listener subscribes the remembered set
    public synchronized void subscribe(Collection<Long> add) {
        ArrayList<Long> fresh = new ArrayList<>();
        for (Long t : add) {
            if (tokens.add(t)) {
                fresh.add(t);
            }
        }
        if (!fresh.isEmpty() && ticker != null && ticker.isConnectionOpen()) {
            ticker.subscribe(fresh);
            ticker.setMode(fresh, KiteTicker.modeFull);
        }
    }

    public synchronized void unsubscribe(Collection<Long> remove) {
        ArrayList<Long> gone = new ArrayList<>();
        for (Long t : remove) {
            if (tokens.remove(t)) {
                gone.add(t);
            }
        }
        if (!gone.isEmpty() && ticker != null && ticker.isConnectionOpen()) {
            ticker.unsubscribe(gone);
        }
    }

    public synchronized void stop() {
        if (ticker == null) {
            return;
        }
        // Otherwise the SDK treats the disconnect as a drop and reconnects
        ticker.setTryReconnection(false);
        ticker.disconnect();
        ticker = null;
    }
}
