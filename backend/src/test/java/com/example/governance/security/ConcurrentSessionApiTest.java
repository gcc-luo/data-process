package com.example.governance.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class ConcurrentSessionApiTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;

    @BeforeEach void setup() {
        jdbc.update("DELETE FROM user_roles WHERE user_id=102");
        jdbc.update("DELETE FROM users WHERE id=102");
        jdbc.update("DELETE FROM roles WHERE id=102");
        jdbc.update("DELETE FROM departments WHERE id=102");
        jdbc.update("INSERT INTO departments(id,name) VALUES (102,'session test')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (102,'session_tester',?,102,TRUE,'v1')", encoder.encode("password"));
    }

    private MockHttpSession login() throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/login").with(csrf())
                        .param("username", "session_tester").param("password", "password"))
                .andExpect(status().isNoContent())
                .andReturn().getRequest().getSession(false);
    }

    @Test void secondLoginExpiresFirstSessionWithExplicitReason() throws Exception {
        var first = login();
        var second = login();

        mvc.perform(get("/api/session").session(first))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("X-Session-Expired", "superseded"))
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.code").value("SESSION_EXPIRED_ELSEWHERE"))
                .andExpect(jsonPath("$.error").value("账号已在其他设备登录"));

        mvc.perform(get("/api/session").session(second)).andExpect(status().isOk());
    }
}
