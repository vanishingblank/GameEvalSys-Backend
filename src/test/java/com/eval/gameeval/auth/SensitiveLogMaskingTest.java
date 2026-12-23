package com.eval.gameeval.auth;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.eval.gameeval.aspect.LogAspect;
import com.eval.gameeval.aspect.LogRecord;
import com.eval.gameeval.aspect.SensitiveDataMasker;
import com.eval.gameeval.models.DTO.User.LoginRequestDTO;
import com.eval.gameeval.models.DTO.User.UserCreateDTO;
import com.eval.gameeval.models.DTO.User.UserPasswordUpdateDTO;
import com.eval.gameeval.models.VO.LoginResponseVO;
import com.eval.gameeval.models.VO.ResponseVO;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 日志脱敏与 LogAspect 单元测试：确认 @LogRecord 审计日志保留，同时密码/Token/Cookie/密钥不落日志。
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("敏感日志脱敏测试")
class SensitiveLogMaskingTest {

    @Mock
    private ProceedingJoinPoint joinPoint;

    @Mock
    private MethodSignature methodSignature;

    private ListAppender<ILoggingEvent> rootAppender;

    private void attachRootAppender() {
        Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        rootAppender = new ListAppender<>();
        rootAppender.start();
        rootLogger.addAppender(rootAppender);
    }

    private String capturedLogs() {
        return rootAppender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .collect(Collectors.joining("\n"));
    }

    @AfterEach
    void detachRootAppender() {
        if (rootAppender != null) {
            Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
            rootLogger.detachAppender(rootAppender);
            rootAppender.stop();
        }
    }

    static class SensitiveDummyController {
        @LogRecord(value = "登录测试", module = "AuthTest")
        public Object submit(LoginRequestDTO request, Object response) {
            return response;
        }

        @LogRecord(value = "失败测试", module = "AuthTest")
        public Object fail(LoginRequestDTO request) {
            return null;
        }
    }

    // ---------------------------------------------------------------- SensitiveDataMasker

    @Test
    @DisplayName("DTO 密码字段脱敏：登录、创建用户、修改密码")
    void dtoPasswordsAreMasked() {
        LoginRequestDTO login = new LoginRequestDTO();
        login.setUsername("alice");
        login.setPassword("P@ssw0rd!");
        String maskedLogin = SensitiveDataMasker.mask(login);
        assertThat(maskedLogin).contains("alice").doesNotContain("P@ssw0rd!").contains("***");

        UserCreateDTO create = new UserCreateDTO();
        UserCreateDTO.UserDTO dto = new UserCreateDTO.UserDTO();
        dto.setUsername("bob");
        dto.setPassword("CreateSecret!1");
        dto.setName("Bob");
        dto.setRole("scorer");
        create.setUsers(List.of(dto));
        String maskedCreate = SensitiveDataMasker.mask(create);
        assertThat(maskedCreate).contains("bob").doesNotContain("CreateSecret!1").contains("***");

        UserPasswordUpdateDTO passwordUpdate = new UserPasswordUpdateDTO();
        passwordUpdate.setOldPassword("OldSecret!1");
        passwordUpdate.setNewPassword("NewSecret!2");
        String maskedPassword = SensitiveDataMasker.mask(passwordUpdate);
        assertThat(maskedPassword).doesNotContain("OldSecret!1").doesNotContain("NewSecret!2").contains("***");
    }

    @Test
    @DisplayName("响应对象中的 Token / refreshToken / Cookie / 密钥脱敏")
    void tokensCookiesAndSecretsAreMasked() {
        LoginResponseVO response = new LoginResponseVO()
                .setToken("access-token-secret")
                .setRefreshToken("refresh-token-secret")
                .setSid("sid-123");
        String masked = SensitiveDataMasker.mask(ResponseVO.success("登录成功", response));
        assertThat(masked)
                .doesNotContain("access-token-secret")
                .doesNotContain("refresh-token-secret")
                .contains("***");

        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("password", "plain-secret");
        nested.put("newPassword", "new-secret");
        nested.put("accessToken", "a-token");
        nested.put("refreshToken", "r-token");
        nested.put("Authorization", "Bearer header-secret");
        nested.put("apiKey", "key-secret");
        nested.put("safe", "visible-value");
        String maskedMap = SensitiveDataMasker.mask(nested);
        assertThat(maskedMap)
                .contains("visible-value")
                .doesNotContain("plain-secret")
                .doesNotContain("new-secret")
                .doesNotContain("a-token")
                .doesNotContain("r-token")
                .doesNotContain("header-secret")
                .doesNotContain("key-secret");

        ResponseEntity<ResponseVO<Object>> entity = ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, "refreshToken=cookie-secret; HttpOnly")
                .body(ResponseVO.success(Map.of("token", "body-token-secret")));
        String maskedEntity = SensitiveDataMasker.mask(entity);
        assertThat(maskedEntity)
                .doesNotContain("cookie-secret")
                .doesNotContain("body-token-secret");
    }

    @Test
    @DisplayName("字符串兜底脱敏：Bearer Token 与 key=value / key:value 形式")
    void fallbackStringMasking() {
        assertThat(SensitiveDataMasker.mask("Bearer abc.def.ghi"))
                .isEqualTo("Bearer ***");
        assertThat(SensitiveDataMasker.maskFallback("password=secret, token=tok123, user=alice"))
                .doesNotContain("secret")
                .doesNotContain("tok123")
                .contains("user=alice");
        assertThat(SensitiveDataMasker.maskFallback("{\"password\":\"p1\",\"refreshToken\":\"r1\"}"))
                .doesNotContain("p1")
                .doesNotContain("r1");
        assertThat(SensitiveDataMasker.maskFallback("authorization: Bearer xyz"))
                .doesNotContain("xyz");
        assertThat(SensitiveDataMasker.maskFallback("no secrets here")).isEqualTo("no secrets here");
    }

    @Test
    @DisplayName("集合/数组中的敏感对象与 Bearer 字符串同样脱敏")
    void collectionsAreMasked() {
        Map<String, Object> item = Map.of("username", "carol", "password", "coll-secret");
        String masked = SensitiveDataMasker.mask(List.of(item, "Bearer list-secret"));
        assertThat(masked)
                .contains("carol")
                .doesNotContain("coll-secret")
                .doesNotContain("list-secret");
    }

    // ---------------------------------------------------------------- LogAspect

    @Test
    @DisplayName("LogAspect 记录参数/返回值时已脱敏，且保留审计日志")
    void logAspectMasksArgumentsAndResult() throws Throwable {
        attachRootAppender();

        Method method = SensitiveDummyController.class.getMethod(
                "submit", LoginRequestDTO.class, Object.class);
        when(joinPoint.getSignature()).thenReturn(methodSignature);
        when(methodSignature.getMethod()).thenReturn(method);
        when(joinPoint.getTarget()).thenReturn(new SensitiveDummyController());
        when(joinPoint.getArgs()).thenReturn(new Object[]{
                new LoginRequestDTO().setUsername("alice").setPassword("AspectSecret!1"),
                ResponseVO.success("ok", Map.of("token", "aspect-token-secret"))
        });
        Object expectedResult = ResponseVO.success("ok", Map.of("token", "aspect-token-secret"));
        when(joinPoint.proceed()).thenReturn(expectedResult);

        Object result = new LogAspect().doAround(joinPoint);

        assertThat(result).isSameAs(expectedResult);
        String logs = capturedLogs();
        assertThat(logs)
                .contains("AuthTest")
                .contains("登录测试")
                .contains("方法开始执行")
                .contains("方法执行完成")
                .contains("***")
                .doesNotContain("AspectSecret!1")
                .doesNotContain("aspect-token-secret");
    }

    @Test
    @DisplayName("LogAspect 异常路径不泄露参数中的密码")
    void logAspectExceptionPathDoesNotLeakSecrets() throws Throwable {
        attachRootAppender();

        Method method = SensitiveDummyController.class.getMethod("fail", LoginRequestDTO.class);
        when(joinPoint.getSignature()).thenReturn(methodSignature);
        when(methodSignature.getMethod()).thenReturn(method);
        when(joinPoint.getTarget()).thenReturn(new SensitiveDummyController());
        when(joinPoint.getArgs()).thenReturn(new Object[]{
                new LoginRequestDTO().setUsername("alice").setPassword("FailSecret!1")
        });
        when(joinPoint.proceed()).thenThrow(new IllegalStateException("boom"));

        assertThatThrownBy(() -> new LogAspect().doAround(joinPoint))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("boom");

        String logs = capturedLogs();
        assertThat(logs)
                .contains("AuthTest")
                .contains("失败测试")
                .contains("方法执行异常")
                .contains("***")
                .doesNotContain("FailSecret!1");
    }
}
