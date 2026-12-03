-- 개발·시험용 "소스" DB (Tibero View 대역). 타깃(ZTBMS_YS_TEST)과 분리. 로컬 전용.
IF DB_ID(N'YS_SRC_TEST') IS NULL
    CREATE DATABASE YS_SRC_TEST COLLATE Korean_Wansung_CI_AS;
GO
