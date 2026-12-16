package kr.shkworld.shktown.service.bank;

import kr.shkworld.shktown.core.bank.LedgerKind;
import org.bukkit.plugin.Plugin;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Core 돈 흐름이 장부(bank.md 3장)에 남기는 입구. 은행이 켜져 있으면 {@link MoneyLedger}가 Bukkit 서비스로 등록되고,
 * 꺼져 있으면 {@link #NONE}이 아무것도 하지 않는다. 장부는 표시용이라 실패해도 돈 흐름을 막지 않는다.
 */
public interface LedgerHook {
    /** 진행 중인 Vault 직접 입출금 하나. 결과에 따라 한 번만 {@link #record} 또는 {@link #abandon}한다. */
    interface Ticket {
        /** 입출금 성공: 비동기로 장부를 쓰고 진행 표시를 닫는다. amount는 부호 있는 금액. */
        void record(LedgerKind kind, BigDecimal amount, String counterpart, String memo);

        /** 입출금 실패·불명: 기록하지 않고 진행 표시만 닫는다 (불명이면 다음 감지 때 기타 입출금으로 잡힌다). */
        void abandon();
    }

    LedgerHook NONE = new LedgerHook() {
        private final Ticket noTicket = new Ticket() {
            @Override
            public void record(LedgerKind kind, BigDecimal amount, String counterpart, String memo) {}

            @Override
            public void abandon() {}
        };

        @Override
        public Ticket begin(UUID player) {
            return noTicket;
        }

        @Override
        public void append(Connection c, UUID player, LedgerKind kind, BigDecimal amount, String counterpart,
                           String ref, String memo) {}
    };

    /** Vault 직접 입출금 직전에 연다. */
    Ticket begin(UUID player);

    /** 작업 기록 흐름: 확정과 같은 DB 트랜잭션 안에서 쓴다. */
    void append(Connection c, UUID player, LedgerKind kind, BigDecimal amount, String counterpart, String ref,
                String memo) throws SQLException;

    /**
     * Vault 입출금 한 번을 장부와 함께 한다. call이 true면 기록하고, false면 기록하지 않는다. 예외는 그대로 던진다
     * (입금 여부를 모르므로 기록하지 않는다).
     *
     * @param amount 부호 있는 금액 (입금 +, 출금 −)
     */
    default boolean move(UUID player, LedgerKind kind, long amount, String counterpart, String memo,
                         BooleanSupplier call) {
        var ticket = begin(player);
        boolean ok;
        try {
            ok = call.getAsBoolean();
        } catch (RuntimeException | Error e) {
            ticket.abandon();
            throw e;
        }
        if (ok) {
            ticket.record(kind, BigDecimal.valueOf(amount), counterpart, memo);
        } else {
            ticket.abandon();
        }
        return ok;
    }

    /** 지금 등록된 장부. 은행이 꺼져 있으면 {@link #NONE}. */
    static LedgerHook of(Plugin plugin) {
        var registration = plugin.getServer().getServicesManager().getRegistration(LedgerHook.class);
        return registration == null ? NONE : registration.getProvider();
    }
}
