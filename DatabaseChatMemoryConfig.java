package com.example.booking.config;

import com.example.booking.service.BookingService;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.jdbc.JdbcChatMemory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * BÀI 4: Cấu hình Persistent ChatMemory sử dụng JdbcChatMemory kết nối tới MySQL
 */
@Configuration
public class DatabaseChatMemoryConfig {

    /**
     * Khởi tạo Bean ChatMemory bền vững lưu trữ trong CSDL MySQL qua JdbcTemplate.
     */
    @Bean
    public ChatMemory chatMemory(JdbcTemplate jdbcTemplate) {
        return JdbcChatMemory.create(jdbcTemplate);
    }

    /**
     * Cấu hình ChatClient tích hợp MessageChatMemoryAdvisor và Booking Tools.
     */
    @Bean
    public ChatClient chatClient(ChatClient.Builder builder, 
                                 ChatMemory chatMemory, 
                                 BookingService bookingService) {
        return builder
                .defaultTools(bookingService)
                .defaultAdvisors(new MessageChatMemoryAdvisor(chatMemory))
                .build();
    }
}
