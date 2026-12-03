package kr.co.rotex.ysync.core;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CardRulesTest {
    private static CardRow row(String type, String auth, String no, String stop) {
        return new CardRow("S100000001", type, auth, "00", no, stop, "20260901000000");
    }

    @Test
    void mobileCardNo_isUsedAsIs() {
        assertThat(CardRules.cardNo(row("0", "0", "M05S100000001N01", "0")).no()).isEqualTo("M05S100000001N01");
        assertThat(CardRules.cardNo(row("0", "1", " B05S100000001N02 ", "0")).no()).isEqualTo("B05S100000001N02");
        assertThat(CardRules.cardNo(row("0", "0", "B05SHORT", "0")).no()).isEqualTo("B05SHORT");
        assertThat(CardRules.cardNo(row("0", "0", "1".repeat(21), "0")).problem().code()).isEqualTo("CARDNO_TOO_LONG");
        assertThat(CardRules.cardNo(row("0", "0", "M05 S1", "0")).problem().code()).isEqualTo("CARDNO_FORMAT");
        assertThat(CardRules.cardNo(row("0", "0", " ", "0")).problem().code()).isEqualTo("CARDNO_MISSING");
    }

    @Test
    void rfCardNo_keepsFirstEightAndPadsTo16() {
        assertThat(CardRules.cardNo(row("1", "2", "1A2B3C4D", "0")).no()).isEqualTo("1A2B3C4D********");
        assertThat(CardRules.cardNo(row("1", "2", "1A2B3C4D99999", "0")).no()).isEqualTo("1A2B3C4D********");
        assertThat(CardRules.cardNo(row("1", "2", "11112222********", "0")).no()).isEqualTo("11112222********");
        assertThat(CardRules.cardNo(row("1", "2", "1A2B3C", "0")).problem().code()).isEqualTo("CARDNO_FORMAT");
        assertThat(CardRules.cardNo(row("1", "2", "1111 2222", "0")).problem().code()).isEqualTo("CARDNO_FORMAT");
        assertThat(CardRules.cardNo(row("1", "2", " ", "0")).problem().code()).isEqualTo("CARDNO_MISSING");
    }

    @Test
    void validate_common() {
        assertThat(CardRules.validate(row("9", "2", "A", "0")).code()).isEqualTo("CARDTYPE_INVALID");
        assertThat(CardRules.validate(row("1", "7", "A", "0")).code()).isEqualTo("AUTHTYPE_INVALID");
        assertThat(CardRules.validate(row("1", "2", "A", "5")).code()).isEqualTo("CARDSTOP_INVALID");
        assertThat(CardRules.validate(row("1", "2", "A", null))).isNull();   // 빈 값은 정상(0)
        assertThat(CardRules.gubun(row("0", "0", "x", "0"))).isEqualTo("2");
        assertThat(CardRules.gubun(row("1", "2", "x", "0"))).isEqualTo("1");
        assertThat(CardRules.gubun(row("0", "1", "x", "0"))).isEqualTo("3");   // BLE
    }

    @Test
    void payload_roundTrip() {
        CardRow r = new CardRow("K", "0", "0", null, "B05S100000001N00", "0", "20260901000000");
        assertThat(CardRow.fromPayload(r.toPayload())).isEqualTo(r);
    }
}
