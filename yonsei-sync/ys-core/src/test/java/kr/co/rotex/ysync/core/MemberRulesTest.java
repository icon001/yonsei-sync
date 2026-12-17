package kr.co.rotex.ysync.core;

import org.junit.jupiter.api.Test;

import java.nio.charset.Charset;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class MemberRulesTest {
    private static final Charset CP949 = Charset.forName("MS949");

    private static MemberRow row(String key, String name, String l1, String gubun, Integer status) {
        return new MemberRow("1", l1, "공대", "L2", "학과", gubun, "학부생", name, key, status, "20260101000000");
    }

    @Test
    void truncate_byBytes_koreanIsTwoBytes() {
        String s = MemberRules.truncateBytes("가나다라마바사아자차카", 20, CP949);
        assertThat(s).isEqualTo("가나다라마바사아자차");
        assertThat(MemberRules.byteLength(s, CP949)).isEqualTo(20);
        assertThat(MemberRules.truncateBytes("abc가", 4, CP949)).isEqualTo("abc");   // 한글 중간에서 자르지 않음
        assertThat(MemberRules.truncateBytes("짧음", 20, CP949)).isEqualTo("짧음");
        assertThat(MemberRules.truncateBytes(null, 5, CP949)).isNull();
    }

    @Test
    void validate_codes() {
        assertThat(MemberRules.validate(row("S1", "홍길동", "A", "5", 1))).isNull();
        assertThat(MemberRules.validate(row(" ", "홍", "A", "5", 1)).code()).isEqualTo("KEY_MISSING");
        assertThat(MemberRules.validate(row("1".repeat(21), "홍", "A", "5", 1)).code()).isEqualTo("KEY_TOO_LONG");
        assertThat(MemberRules.validate(row("S1", "", "A", "5", 1)).code()).isEqualTo("NAME_MISSING");
        assertThat(MemberRules.validate(row("S1", "홍", null, "5", 1))).isNull();   // 상위부서 없음은 허용(지점 000)
        assertThat(MemberRules.validate(row("S1", "홍", "A", "X", 1)).code()).isEqualTo("GUBUN_INVALID");
        assertThat(MemberRules.validate(row("S1", "홍", "A", "5", 9)).code()).isEqualTo("STATUS_INVALID");
        assertThat(MemberRules.validate(row("S1", "홍", "A", "5", null))).isNull();   // NULL 상태는 제적(4)으로 처리
    }

    @Test
    void nullStatus_isExpelled() {
        MemberRow r = row("S1", "홍", "A", "5", null);
        assertThat(r.status()).isEqualTo(4);
        assertThat(MemberRules.wgCode(r)).isEqualTo("4");
        assertThat(MemberRules.isRetired(r)).isTrue();
        assertThat(MemberRules.hash(r)).isEqualTo(MemberRules.hash(row("S1", "홍", "A", "5", 4)));
    }

    @Test
    void blankGubun_isUnknown() {
        for (String g : new String[]{null, "", " "}) {
            MemberRow r = row("S1", "홍", "A", g, 1);
            assertThat(r.gubun()).isEqualTo("0");
            assertThat(r.gubunName()).isEqualTo("상태모름");
            assertThat(MemberRules.validate(r)).isNull();
            assertThat(MemberRules.posiCode(r.gubun())).isEqualTo("000");
        }
        assertThat(MemberRules.isRetired(row("S1", "홍", "A", null, null))).isTrue();   // 상태도 NULL이면 제적
    }

    @Test
    void statusAndDates() {
        assertThat(MemberRules.wgCode(1)).isEqualTo("1");
        assertThat(MemberRules.wgCode(2)).isEqualTo("2");
        assertThat(MemberRules.wgCode(3)).isEqualTo("3");
        assertThat(MemberRules.wgCode(4)).isEqualTo("4");
        assertThat(MemberRules.wgCode(5)).isEqualTo("5");
        assertThat(MemberRules.isRetired(2)).isFalse();
        assertThat(MemberRules.isRetired(5)).isTrue();
        // 학부생(구분 5)의 수료는 재직 상태로 등록, 그 밖의 수료·졸업·제적은 퇴직
        assertThat(MemberRules.wgCode(new MemberRow("1", "L1", "A", "L2", "B", "5", "학부생", "홍", "K", 5, "20260901000000"))).isEqualTo("5");
        assertThat(MemberRules.wgCode(new MemberRow("1", "L1", "A", "L2", "B", "4", "대학원생", "홍", "K", 5, "20260901000000"))).isEqualTo("6");
        assertThat(MemberRules.wgCode(new MemberRow("1", "L1", "A", "L2", "B", "5", "학부생", "홍", "K", 3, "20260901000000"))).isEqualTo("3");
        assertThat(MemberRules.isRetired(new MemberRow("1", "L1", "A", "L2", "B", "5", "학부생", "홍", "K", 5, "20260901000000"))).isFalse();
        assertThat(MemberRules.posiCode("5")).isEqualTo("005");
    }

    @Test
    void hash_changesOnFieldOrStatus_ignoresWhitespace() {
        MemberRow a = row("S1", "홍길동", "A", "5", 1);
        MemberRow same = row(" S1 ", "홍길동 ", "A", "5", 1);
        MemberRow other = row("S1", "홍길순", "A", "5", 1);
        assertThat(MemberRules.hash(a)).isEqualTo(MemberRules.hash(same)).hasSize(64);
        assertThat(MemberRules.hash(a)).isNotEqualTo(MemberRules.hash(other));
        assertThat(MemberRules.hash(a)).isNotEqualTo(MemberRules.hash(row("S1", "홍길동", "A", "5", 3)));
    }
}
