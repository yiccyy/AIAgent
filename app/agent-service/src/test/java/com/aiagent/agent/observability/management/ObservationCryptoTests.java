package com.aiagent.agent.observability.management;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Base64;
import org.junit.jupiter.api.Test;

/** 验证密码和会话凭据的安全属性，防止把秘密正文持久化。 */
class ObservationCryptoTests {
    @Test
    void passwordUsesIndependentSaltAndRejectsWrongInput() {
        String password = "测试密码-OnlyForTests-6382";
        String first = ObservationCrypto.password(password);
        String second = ObservationCrypto.password(password);

        assertThat(first).isNotEqualTo(second).doesNotContain(password);
        assertThat(ObservationCrypto.matches(password, first)).isTrue();
        assertThat(ObservationCrypto.matches("错误密码", first)).isFalse();
        assertThat(ObservationCrypto.matches(password, "无效编码")).isFalse();
    }

    @Test
    void sessionTokensHaveIndependent256BitRandomValues() {
        String first = ObservationCrypto.token();
        String second = ObservationCrypto.token();

        assertThat(Base64.getUrlDecoder().decode(first)).hasSize(32);
        assertThat(first).isNotEqualTo(second);
        assertThat(ObservationCrypto.hash(first)).hasSize(64).isNotEqualTo(first);
        assertThat(ObservationCrypto.hash(first)).isEqualTo(ObservationCrypto.hash(first));
        assertThat(ObservationCrypto.hash(first)).isNotEqualTo(ObservationCrypto.hash(second));
    }
}
