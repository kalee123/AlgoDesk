package com.app.algodesk.repository;

import com.app.algodesk.entity.InstrumentEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface InstrumentRepository extends JpaRepository<InstrumentEntity, Long> {

    // e.g. ("NSE", "RELIANCE") -> instrument token for the WebSocket
    Optional<InstrumentEntity> findByExchangeAndTradingsymbol(String exchange, String tradingsymbol);

    // Map an incoming tick back to its instrument. Only safe while expired rows are removed on refresh,
    // because a token can belong to a different contract after expiry.
    Optional<InstrumentEntity> findByInstrumentToken(Long instrumentToken);

    // For a symbol search box
    List<InstrumentEntity> findTop20ByTradingsymbolStartingWithIgnoreCase(String prefix);

    // Search box ranking: "NIFTY" matches thousands of options, so put the useful rows first:
    // exact symbol match, then indices, stocks, futures, options; NSE before BSE; nearest expiry first.
    // query must already be upper-cased; pass a Pageable to limit the result count.
    // includeOptions = false drops CE/PE contracts in the query itself, so the 20 results are all useful rows.
    // The brackets around the two LIKEs matter: AND binds tighter than OR.
    @Query("""
            SELECT i FROM InstrumentEntity i
            WHERE (UPPER(i.tradingsymbol) LIKE CONCAT(:query, '%')
                   OR UPPER(i.name) LIKE CONCAT(:query, '%'))
              AND (:includeOptions = true OR COALESCE(i.instrumentType, '') NOT IN ('CE', 'PE'))
            ORDER BY
                CASE WHEN UPPER(i.tradingsymbol) = :query THEN 0 ELSE 1 END,
                CASE
                    WHEN i.segment = 'INDICES' THEN 0
                    WHEN i.instrumentType = 'EQ' THEN 1
                    WHEN i.instrumentType = 'FUT' THEN 2
                    ELSE 3
                END,
                CASE i.exchange WHEN 'NSE' THEN 0 WHEN 'NFO' THEN 0 ELSE 1 END,
                i.expiry ASC NULLS FIRST,
                i.tradingsymbol
            """)
    List<InstrumentEntity> search(@Param("query") String query, @Param("includeOptions") boolean includeOptions,
                                  Pageable pageable);

    // ---------- Option chain ----------
    // Option contracts live in NFO-OPT (NSE) and BFO-OPT (BSE); 'name' is the underlying, e.g. NIFTY, RELIANCE

    @Query("""
            SELECT DISTINCT i.name FROM InstrumentEntity i
            WHERE i.segment IN ('NFO-OPT', 'BFO-OPT') AND i.name IS NOT NULL
            ORDER BY i.name
            """)
    List<String> findOptionUnderlyings();

    @Query("""
            SELECT DISTINCT i.expiry FROM InstrumentEntity i
            WHERE i.name = :name AND i.segment IN ('NFO-OPT', 'BFO-OPT') AND i.expiry >= :from
            ORDER BY i.expiry
            """)
    List<LocalDate> findOptionExpiries(@Param("name") String name, @Param("from") LocalDate from);

    // Every CE and PE of one underlying for one expiry (one row per contract)
    @Query("""
            SELECT i FROM InstrumentEntity i
            WHERE i.name = :name AND i.expiry = :expiry AND i.segment IN ('NFO-OPT', 'BFO-OPT')
            ORDER BY i.strike, i.instrumentType
            """)
    List<InstrumentEntity> findOptionContracts(@Param("name") String name, @Param("expiry") LocalDate expiry);
}
