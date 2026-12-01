package com.example.security

import com.example.CrudApplication
import com.example.model.Role
import com.example.model.User
import com.example.repository.UserRepository
import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

@SpringBootTest(classes = [CrudApplication::class])
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthenticationIntegrationTest {

    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var userRepository: UserRepository

    @Autowired
    private lateinit var passwordEncoder: PasswordEncoder

    @Autowired
    private lateinit var objectMapper: ObjectMapper

    private lateinit var users: Map<Role, User>

    @BeforeEach
    fun setUp() {
        userRepository.deleteAll()
        users = Role.entries.associateWith { role ->
            userRepository.save(
                User(
                    firstname = role.name.lowercase(),
                    lastname = "Test",
                    email = "${role.name.lowercase()}@test.local",
                    pass = passwordEncoder.encode("Password123!"),
                    phone = "",
                    address = "",
                    role = role,
                    deleted = false,
                    blocked = false,
                )
            )
        }
    }

    @Test
    fun `login and current session return the persisted role for all roles`() {
        Role.entries.forEach { role ->
            val token = login(role)

            mockMvc.get("/auth/me") {
                header("Authorization", "Bearer $token")
            }.andExpect {
                status { isOk() }
                jsonPath("$.email") { value(users.getValue(role).email) }
                jsonPath("$.role") { value(role.name) }
            }
        }
    }

    @Test
    fun `public registration ignores privileged and security fields`() {
        mockMvc.post("/auth/register") {
            contentType = MediaType.APPLICATION_JSON
            content = """
                {
                  "firstname":"public-user",
                  "email":"public@test.local",
                  "pass":"Password123!",
                  "role":"SUPER_ADMIN",
                  "blocked":true,
                  "deleted":true,
                  "mustChangePassword":true
                }
            """.trimIndent()
        }.andExpect {
            status { isOk() }
            jsonPath("$.role") { value("USER") }
            jsonPath("$.blocked") { value(false) }
            jsonPath("$.deleted") { value(false) }
            jsonPath("$.mustChangePassword") { value(false) }
        }

        val saved = userRepository.findByEmail("public@test.local").orElseThrow()
        assertThat(saved.role).isEqualTo(Role.USER)
    }

    @Test
    fun `user management endpoint enforces anonymous and role matrix`() {
        mockMvc.get("/users").andExpect { status { isUnauthorized() } }
        mockMvc.get("/users") {
            header("Authorization", "Bearer ${login(Role.USER)}")
        }.andExpect { status { isForbidden() } }
        mockMvc.get("/users") {
            header("Authorization", "Bearer ${login(Role.ADMIN)}")
        }.andExpect { status { isOk() } }
        mockMvc.get("/users") {
            header("Authorization", "Bearer ${login(Role.SUPER_ADMIN)}")
        }.andExpect { status { isOk() } }
    }

    @Test
    fun `AI diagnostics are restricted to super admin`() {
        mockMvc.get("/admin/ai/diagnostics") { header("Authorization", "Bearer ${login(Role.USER)}") }
            .andExpect { status { isForbidden() } }
        mockMvc.get("/admin/ai/diagnostics") { header("Authorization", "Bearer ${login(Role.ADMIN)}") }
            .andExpect { status { isForbidden() } }
        mockMvc.get("/admin/ai/diagnostics") { header("Authorization", "Bearer ${login(Role.SUPER_ADMIN)}") }
            .andExpect { status { isOk() } }
    }

    @Test
    fun `invalid token returns 401 while public login ignores stale bearer token`() {
        mockMvc.get("/auth/me") {
            header("Authorization", "Bearer malformed-token")
        }.andExpect { status { isUnauthorized() } }

        mockMvc.post("/auth/login") {
            header("Authorization", "Bearer malformed-token")
            contentType = MediaType.APPLICATION_JSON
            content = credentials(Role.ADMIN)
        }.andExpect {
            status { isOk() }
            jsonPath("$.user.role") { value("ADMIN") }
        }
    }

    @Test
    fun `blocking a user invalidates an already issued token`() {
        val token = login(Role.USER)
        val user = users.getValue(Role.USER)
        user.blocked = true
        userRepository.saveAndFlush(user)

        mockMvc.get("/auth/me") {
            header("Authorization", "Bearer $token")
        }.andExpect { status { isUnauthorized() } }
    }

    private fun login(role: Role): String {
        val response = mockMvc.post("/auth/login") {
            contentType = MediaType.APPLICATION_JSON
            content = credentials(role)
        }.andExpect {
            status { isOk() }
            jsonPath("$.user.role") { value(role.name) }
        }.andReturn().response.contentAsString
        return objectMapper.readTree(response).path("token").asText()
    }

    private fun credentials(role: Role): String {
        return objectMapper.writeValueAsString(
            mapOf(
                "email" to users.getValue(role).email,
                "password" to "Password123!",
            )
        )
    }
}
