package br.com.ia369.virtual_assistant.config;

import java.time.Duration;

import br.com.ia369.virtual_assistant.cnpj.CNPJTools;
import jakarta.annotation.PostConstruct;
import org.slf4j.LoggerFactory;
import br.com.ia369.virtual_assistant.chat.PromptLoggingAdvisor;
//import br.com.ia369.virtual_assistant.ferias.FeriasTools;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.memory.repository.redis.RedisChatMemoryRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;

import redis.clients.jedis.RedisClient;

@Configuration
public class ChatClientConfig {

        private static final org.slf4j.Logger log = LoggerFactory.getLogger(ChatClientConfig.class);

        @Value("${app.memory.max-messages}")
        private int maxMessages;

        @Value("${spring.ai.anthropic.api-key:NOT_FOUND}")
        private String anthropicApiKey;

        @Value("${spring.ai.google.genai.api-key:NOT_FOUND}")
        private String geminiApiKey;

        @PostConstruct
        public void verifyConfig() {
                if (!"NOT_FOUND".equals(geminiApiKey) && !geminiApiKey.isEmpty()) {
                        log.info("✅ GEMINI_API_KEY carregada com sucesso. (Inicia com: {}...)",
                                        geminiApiKey.substring(0, Math.min(geminiApiKey.length(), 7)));
                } else if (!"NOT_FOUND".equals(anthropicApiKey) && !anthropicApiKey.isEmpty()) {
                        log.info("✅ ANTHROPIC_API_KEY carregada com sucesso. (Inicia com: {}...)",
                                        anthropicApiKey.substring(0, Math.min(anthropicApiKey.length(), 7)));
                } else {
                        log.warn("⚠️ Nenhuma chave de API para o modelo de Chat (Anthropic/Gemini) foi fornecida.");
                }
        }

        @Value("${spring.ai.chat.memory.redis.host:localhost}")
        private String redisHost;

        @Value("${spring.ai.chat.memory.redis.port:6379}")
        private int redisPort;

        @Value("${spring.ai.chat.memory.redis.time-to-live:P7D}")
        private Duration redisTimeToLive;

        @Bean
        public RedisChatMemoryRepository redisChatMemoryRepository() {
                return RedisChatMemoryRepository.builder()
                                .jedisClient(RedisClient.create(redisHost, redisPort))
                                .initializeSchema(true)
                                .timeToLive(redisTimeToLive)
                                .build();
        }

        @Bean
        public ChatMemory chatMemory(RedisChatMemoryRepository repository) {
                return MessageWindowChatMemory.builder()
                                .chatMemoryRepository(repository)
                                .maxMessages(maxMessages)
                                .build();
        }

        @Bean
        public ChatClient chatClient(
                        ChatClient.Builder builder,
                        ChatMemory chatMemory,
                        CNPJTools feriasTools,
                        @Value("${app.prompt.system-resource}") Resource systemPromptResource)
                        throws java.io.IOException {

                // Sem prompt nao ha assistente: a falta do arquivo impede a subida da aplicacao
                // Trechos entre <!-- e --> ficam no arquivo, mas nao sao enviados ao modelo
                String systemPrompt = systemPromptResource
                                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8)
                                .replaceAll("(?s)<!--.*?-->", "");
                log.info("✅ System Prompt carregado de: {}", systemPromptResource.getDescription());

                return builder
                                .defaultSystem(systemPrompt)
                                .defaultTools(feriasTools)
                                .defaultAdvisors(
                                                MessageChatMemoryAdvisor.builder(chatMemory).build(),
                                                // order alto: loga o prompt ja com o historico injetado
                                                new PromptLoggingAdvisor(1000))
                                .build();
        }
}
