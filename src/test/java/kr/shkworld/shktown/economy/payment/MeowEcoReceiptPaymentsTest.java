package kr.shkworld.shktown.economy.payment;

import com.xiaoyiluck.meoweco.api.MeowEcoAPI;
import kr.shkworld.shktown.economy.journal.EconomyTypes.ReceiptState;
import kr.shkworld.shktown.economy.payment.ReceiptPayments.DebitOutcome;
import kr.shkworld.shktown.economy.payment.ReceiptPayments.ReceiptReference;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 가짜 MeowEco로 어댑터의 판정 규칙을 검증한다. 가짜의 반환값은 economy.md 8.1·8.3에서 런타임으로 관찰한 동작을 따른다.
 * 실제 MeowEco 호출 경로와 버전 변경은 이 테스트로 검증되지 않는다 (S4 샌드박스).
 */
class MeowEcoReceiptPaymentsTest {
    static final UUID PLAYER = UUID.randomUUID();
    static final ReceiptReference REF = ReceiptReference.of(UUID.randomUUID());
    static final BigDecimal PRICE = new BigDecimal("1500");

    /** S9 M3: 영수증 동작을 확인한 버전만 정상 모드. 접미사·다른 버전·없음은 모두 제한 모드. */
    @Test
    void onlyTheVerifiedVersionIsSupported() {
        assertTrue(MeowEcoReceiptPayments.supports("26.11.0"));
        for (var other : new String[]{"26.11.1", "26.10.0", "26.11.0-SNAPSHOT", " 26.11.0", "", null}) {
            assertFalse(MeowEcoReceiptPayments.supports(other), String.valueOf(other));
        }
    }

    /** 한 번의 supplier 호출이 돌려주는 가짜 MeowEco 인스턴스. 호출 기록을 남긴다. */
    static final class FakeMeowEco {
        final int instance;
        final List<String> calls;
        Object debitResult;   // Boolean 또는 던질 RuntimeException
        Object stateResult;   // String(null 가능) 또는 던질 RuntimeException

        FakeMeowEco(int instance, List<String> calls, Object debitResult, Object stateResult) {
            this.instance = instance;
            this.calls = calls;
            this.debitResult = debitResult;
            this.stateResult = stateResult;
        }

        MeowEcoAPI proxy() {
            return (MeowEcoAPI) Proxy.newProxyInstance(MeowEcoAPI.class.getClassLoader(), new Class<?>[]{MeowEcoAPI.class},
                    (self, method, args) -> switch (method.getName()) {
                        case "debitWithReceipt" -> {
                            calls.add("debit#" + instance + " " + args[0] + " " + args[1] + " " + args[2] + " " + args[3] + " playerTrade=" + args[4]);
                            yield answer(debitResult);
                        }
                        case "getReceiptState" -> {
                            calls.add("state#" + instance + " " + args[2]);
                            yield answer(stateResult);
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }

        private static Object answer(Object result) {
            if (result instanceof RuntimeException e) {
                throw e;
            }
            return result;
        }
    }

    final List<String> calls = new ArrayList<>();
    int supplied;

    /** supplier가 불릴 때마다 새 인스턴스를 준다. 출금과 조회가 같은 인스턴스를 쓰는지 확인하기 위함. */
    MeowEcoReceiptPayments adapter(Object debitResult, Object stateResult) {
        Supplier<MeowEcoAPI> supplier = () -> new FakeMeowEco(++supplied, calls, debitResult, stateResult).proxy();
        return new MeowEcoReceiptPayments(supplier);
    }

    // ---- debit 판정표 (economy.md 8.5) ----

    @Test
    void trueAndDebitedIsDebited() {
        var result = adapter(true, "DEBITED").debit(PLAYER, "won", PRICE, REF);
        assertEquals(DebitOutcome.DEBITED, result.outcome());
        assertEquals(ReceiptState.DEBITED, result.observed());
        assertEquals(List.of(
                "debit#1 " + PLAYER + " won 1500.0 " + REF.value() + " playerTrade=false",
                "state#1 " + REF.value()), calls, "출금과 직후 조회는 같은 인스턴스(#1), playerTrade=false");
    }

    @Test
    void trueWithoutDebitedReceiptIsUnknown() {
        for (var state : new String[]{"MISSING", "REFUNDED", "UNAVAILABLE", "RESERVED", null}) {
            var result = adapter(true, state).debit(PLAYER, "won", PRICE, REF);
            assertEquals(DebitOutcome.UNKNOWN, result.outcome(), "true + " + state);
        }
    }

    /** 잔액 부족(8.1)과 같은 관측. NOT_DEBITED는 관측일 뿐 취소 판단은 S4 책임이다. */
    @Test
    void falseAndMissingIsNotDebited() {
        var result = adapter(false, "MISSING").debit(PLAYER, "won", PRICE, REF);
        assertEquals(DebitOutcome.NOT_DEBITED, result.outcome());
        assertEquals(ReceiptState.MISSING, result.observed());
        assertEquals(2, calls.size(), "false여도 반드시 직후 조회한다");
    }

    /** 영수증 테이블 장애(8.1 장애 주입)와 같은 관측: false + UNAVAILABLE은 "안 됨"이 아니다. */
    @Test
    void falseWithAnythingButMissingIsUnknown() {
        for (var state : new String[]{"UNAVAILABLE", "DEBITED", "REFUNDED", "RESERVED", "missing", null}) {
            var result = adapter(false, state).debit(PLAYER, "won", PRICE, REF);
            assertEquals(DebitOutcome.UNKNOWN, result.outcome(), "false + " + state);
        }
    }

    @Test
    void exceptionDuringDebitIsUnknownAndIsNotFollowedByOptimisticLookup() {
        var result = adapter(new IllegalStateException("db"), "MISSING").debit(PLAYER, "won", PRICE, REF);
        assertEquals(DebitOutcome.UNKNOWN, result.outcome());
        assertNull(result.observed());
        assertEquals(1, calls.size(), "예외 후 MISSING 조회로 '안 됨'이라 낙관하지 않는다");
    }

    @Test
    void exceptionDuringLookupIsUnknown() {
        var result = adapter(false, new IllegalStateException("db")).debit(PLAYER, "won", PRICE, REF);
        assertEquals(DebitOutcome.UNKNOWN, result.outcome());
        assertEquals(ReceiptState.UNAVAILABLE, result.observed());
    }

    @Test
    void providerUnavailableMeansNotAttempted() {
        var missingPlugin = new MeowEcoReceiptPayments(() -> { throw new NoClassDefFoundError("MeowEcoAPI"); });
        var notReady = new MeowEcoReceiptPayments(() -> null);
        for (var adapter : List.of(missingPlugin, notReady)) {
            assertFalse(adapter.available());
            assertEquals(DebitOutcome.NOT_ATTEMPTED, adapter.debit(PLAYER, "won", PRICE, REF).outcome());
            assertEquals(ReceiptState.UNAVAILABLE, adapter.lookup(PLAYER, "won", REF).state());
        }
        assertTrue(adapter(true, "DEBITED").available(), "available은 API를 얻을 수 있는지만 본다 (DB 쓰기 정상 보장 아님)");
    }

    /** 시작 시 통화 검사. 가짜는 MeowEco 26.11.0의 getCurrency처럼 소문자로 찾고 없으면 null을 준다 (바이트코드 확인). */
    @Test
    void currencyMustBeRegisteredWithTheExactId() {
        var money = new com.xiaoyiluck.meoweco.objects.Currency("money", "머니", "원", "", 0, 2, 0);
        Supplier<MeowEcoAPI> supplier = () -> (MeowEcoAPI) Proxy.newProxyInstance(MeowEcoAPI.class.getClassLoader(),
                new Class<?>[]{MeowEcoAPI.class}, (self, method, args) -> {
                    if (!method.getName().equals("getCurrency")) {
                        throw new UnsupportedOperationException(method.getName());
                    }
                    return "money".equals(((String) args[0]).toLowerCase(java.util.Locale.ROOT)) ? money : null;
                });
        var adapter = new MeowEcoReceiptPayments(supplier);

        assertTrue(adapter.hasCurrency("money"));
        assertFalse(adapter.hasCurrency("Money"), "MeowEco는 찾아 주지만 설정은 등록 ID와 정확히 같아야 한다");
        assertFalse(adapter.hasCurrency("won"), "미등록 통화");
        assertFalse(adapter.hasCurrency(" "));
        assertFalse(new MeowEcoReceiptPayments(() -> null).hasCurrency("money"), "MeowEco 미가동");
        assertFalse(new MeowEcoReceiptPayments(() -> { throw new IllegalStateException(); }).hasCurrency("money"));
    }

    // ---- 호출 전 검증: 잘못된 입력은 MeowEco를 부르지 않는다 ----

    @Test
    void invalidReferencesAreRejectedBeforeAnyCall() {
        for (var bad : new String[]{"a".repeat(129), "has space", "한글", "", null}) {
            assertThrows(IllegalArgumentException.class, () -> new ReceiptReference(bad), String.valueOf(bad));
        }
        assertDoesNotThrow(() -> new ReceiptReference("a".repeat(128)));
        assertDoesNotThrow(() -> new ReceiptReference("shk_promo:" + UUID.randomUUID()));
        var upper = UUID.fromString("ABCDEF01-2345-6789-ABCD-EF0123456789");
        assertEquals("abcdef01-2345-6789-abcd-ef0123456789", ReceiptReference.of(upper).value());
    }

    @Test
    void invalidAmountsAndCurrencyAreRejectedBeforeAnyCall() {
        var adapter = adapter(true, "DEBITED");
        for (var bad : new String[]{"0", "-1", "12345678901234567.89"}) {
            assertThrows(IllegalArgumentException.class, () -> adapter.debit(PLAYER, "won", new BigDecimal(bad), REF), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> adapter.debit(PLAYER, " ", PRICE, REF));
        assertThrows(IllegalArgumentException.class, () -> adapter.debit(PLAYER, "won", null, REF));
        assertTrue(calls.isEmpty(), "검증 실패 시 MeowEco 호출 0회");
        assertEquals(DebitOutcome.DEBITED, adapter.debit(PLAYER, "won", new BigDecimal("12.34"), REF).outcome());
    }

    // ---- lookup ----

    @Test
    void lookupAcceptsOnlyTheFourObservedValues() {
        for (var state : ReceiptState.values()) {
            var lookup = adapter(true, state.name()).lookup(PLAYER, "won", REF);
            assertEquals(state, lookup.state());
            assertEquals(state.name(), lookup.raw());
        }
        var reserved = adapter(true, "RESERVED").lookup(PLAYER, "won", REF);
        assertEquals(ReceiptState.UNAVAILABLE, reserved.state());
        assertEquals("RESERVED", reserved.raw(), "알 수 없는 값의 원문은 기록용으로 보존");
        assertEquals(ReceiptState.UNAVAILABLE, adapter(true, null).lookup(PLAYER, "won", REF).state());
        assertEquals(ReceiptState.UNAVAILABLE,
                adapter(true, new IllegalStateException("db")).lookup(PLAYER, "won", REF).state());
    }
}
