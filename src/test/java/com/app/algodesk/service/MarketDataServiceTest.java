package com.app.algodesk.service;

import com.app.algodesk.broker.kite.KiteTickerClient;
import com.app.algodesk.models.LiveTick;
import com.zerodhatech.models.Tick;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MarketDataServiceTest {

    private final KiteTickerClient ticker = mock(KiteTickerClient.class);
    private final MarketDataService service = new MarketDataService(ticker);

    @Test
    void unsubscribesOnlyWhenTheLastListenerLeaves() {
        when(ticker.isRunning()).thenReturn(true);
        Consumer<LiveTick> browserA = t -> { };
        Consumer<LiveTick> browserB = t -> { };

        Runnable stopA = service.listen(738561L, browserA, "token");
        Runnable stopB = service.listen(738561L, browserB, "token");

        stopA.run();
        verify(ticker, never()).unsubscribe(any());   // B is still watching

        stopB.run();
        stopB.run();                                  // completion + error can both fire: must be harmless
        verify(ticker, times(1)).unsubscribe(List.of(738561L));
    }

    @Test
    void startsTheTickerIfItIsNotRunning() throws Throwable {
        when(ticker.isRunning()).thenReturn(false);

        service.listen(256265L, t -> { }, "access-token");

        verify(ticker).start(org.mockito.ArgumentMatchers.eq("access-token"), any());
        verify(ticker).subscribe(List.of(256265L));
    }

    @Test
    void kiteTickBecomesOurLiveTick() {
        Tick tick = new Tick();
        tick.setInstrumentToken(738561L);
        tick.setLastTradedPrice(2945.1);
        tick.setVolumeTradedToday(1_234_567L);
        tick.setTickTimestamp(new Date(1_766_132_700_000L));

        LiveTick live = MarketDataService.toLiveTick(tick);

        assertEquals(738561L, live.instrumentToken());
        assertEquals(2945.1, live.ltp());
        assertEquals(1_234_567L, live.volumeToday());
        assertEquals(1_766_132_700L, live.time());
    }
}
