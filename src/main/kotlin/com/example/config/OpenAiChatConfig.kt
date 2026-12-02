package com.example.config

import io.micrometer.observation.ObservationRegistry
import org.springframework.ai.chat.observation.ChatModelObservationConvention
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatProperties
import org.springframework.ai.model.tool.ToolCallingManager
import org.springframework.ai.model.tool.ToolExecutionEligibilityPredicate
import org.springframework.ai.openai.OpenAiChatModel
import org.springframework.ai.openai.api.OpenAiApi
import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.retry.support.RetryTemplate

@Configuration(proxyBeanMethods = false)
class OpenAiChatConfig {

    @Bean
    fun openAiChatModel(
        openAiApi: OpenAiApi,
        properties: OpenAiChatProperties,
        toolCallingManager: ToolCallingManager,
        retryTemplate: RetryTemplate,
        observationRegistry: ObjectProvider<ObservationRegistry>,
        observationConvention: ObjectProvider<ChatModelObservationConvention>,
        toolExecutionEligibilityPredicate: ObjectProvider<ToolExecutionEligibilityPredicate>,
    ): OpenAiChatModel {
        val options = properties.options.copy().apply {
            temperature = null
        }
        val builder = OpenAiChatModel.builder()
            .openAiApi(openAiApi)
            .defaultOptions(options)
            .toolCallingManager(toolCallingManager)
            .retryTemplate(retryTemplate)
            .observationRegistry(observationRegistry.getIfAvailable { ObservationRegistry.NOOP })

        toolExecutionEligibilityPredicate.ifAvailable?.let(builder::toolExecutionEligibilityPredicate)
        return builder.build().also { model ->
            observationConvention.ifAvailable?.let(model::setObservationConvention)
        }
    }
}
