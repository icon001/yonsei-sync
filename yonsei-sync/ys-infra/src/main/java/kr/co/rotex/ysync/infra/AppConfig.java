package kr.co.rotex.ysync.infra;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import kr.co.rotex.ysync.core.SourceDbType;

/** 환경설정. 비밀번호는 SecretCipher로 암호화한 값(passwordEnc)만 저장한다. */
@JsonIgnoreProperties(ignoreUnknown = true)
public class AppConfig {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Db {
        public String url = "";
        public String user = "";
        public String passwordEnc = "";
        public String driverClass = "";   // 비어 있으면 SourceDbType 기본값
    }

    public SourceDbType sourceType = SourceDbType.MSSQL;
    public Db source = new Db();
    public Db target = new Db();
    public String driverDir = "lib/drivers";
    public String dailyTime = "02:00";    // HH:mm
    public int pollSeconds = 5;
    public boolean dryRun = true;         // 기본은 쓰기 없는 시험 모드
    public int retentionDays = 90;

    // --- Y_MEMBER 변환 설정 ---
    public String groupCode = "1234567890";   // ZTBMS GROUP_CODE (캠퍼스 분리 정책 확정 전까지 단일)
    public String companyCode = "001";       // TB_*.CO_COMPANYCODE 고정값(학교 전체가 한 회사)
    public String companyName = "연세대학교";  // TB_COMPANY에 회사 행이 없을 때 만드는 이름
    public String memberTable = "Y_MEMBER";       // 소스 구성원 테이블/뷰 이름
    public String cardTable = "Y_MCARDTYPE";      // 소스 카드 테이블/뷰 이름
    public String memberKeyColumn = "Y_YEY";  // 최종 규격서의 키 컬럼명
    public int retiredKeepMonths = 12;       // 퇴직 후 이 개월이 지나면 사원·카드·카드권한 삭제(0이면 삭제 안 함)
    public String campus = "1";              // 연동할 Y_CAMPUS 값(1 서울, 2 원주). 비우면 전체 캠퍼스
    public int batchSize = 500;              // 커밋 단위
}
