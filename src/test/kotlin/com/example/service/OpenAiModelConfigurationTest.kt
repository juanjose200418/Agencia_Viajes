package com.example.service

import com.example.CrudApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.ai.chat.model.ChatModel
import org.springframework.ai.openai.OpenAiChatOptions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles

@SpringBootTest(classes = [CrudApplication::class], webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class OpenAiModelConfigurationTest {
    @Autowired
    private lateinit var chatModel: ChatModel

    @Test
    fun `Spring AI binds GPT 5_4 mini compatible chat completion options`() {
        val options = chatModel.defaultOptions as OpenAiChatOptions

        assertThat(options.model).isEqualTo("gpt-5.4-mini")
        assertThat(options.maxTokens).isNull()
        assertThat(options.maxCompletionTokens).isEqualTo(1200)
        assertThat(options.temperature).isNull()
        assertThat(options.reasoningEffort).isEqualTo("none")
    }
}
