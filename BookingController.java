package com.example.booking.controller;

import com.example.booking.dto.BookingChatResponse;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.AbstractChatMemoryAdvisor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.UUID;

/**
 * BÀI 4: REST Controller với logic phòng thủ Session-Safety dựa trên conversationId
 */
@RestController
@RequestMapping("/api/booking")
public class BookingController {

    private final ChatClient chatClient;

    private static final String SYSTEM_PROMPT_TEMPLATE = """
            Bạn là Trợ lý AI đặt phòng thông minh của khách sạn R-Hotels.
            Hôm nay là: {currentDate} (yyyy-MM-dd).
            Hãy sử dụng lịch sử trò chuyện và các công cụ sẵn có để hỗ trợ khách hàng kiểm tra phòng và tính giá một cách chính xác.
            """;

    public BookingController(ChatClient chatClient) {
        this.chatClient = chatClient;
    }

    @PostMapping("/chat")
    public BookingChatResponse chat(
            @RequestParam(required = false) String conversationId,
            @RequestParam String message) {

        // 1. Logic phòng thủ Session ID:
        // Nếu Client không truyền conversationId hoặc truyền rỗng, tự sinh UUID ngẫu nhiên
        String effectiveConversationId = (conversationId == null || conversationId.trim().isEmpty())
                ? UUID.randomUUID().toString()
                : conversationId.trim();

        String today = LocalDate.now().toString();

        // 2. Kích hoạt ChatClient với conversationId động
        String responseContent = this.chatClient.prompt()
                .system(s -> s.text(SYSTEM_PROMPT_TEMPLATE).param("currentDate", today))
                .advisors(advisor -> advisor
                        // Gán Session ID vào khóa chuẩn của Spring AI
                        .param(AbstractChatMemoryAdvisor.CHAT_MEMORY_CONVERSATION_ID_KEY, effectiveConversationId)
                        // Giới hạn đọc tối đa 20 lượt tương tác gần nhất
                        .param(AbstractChatMemoryAdvisor.CHAT_MEMORY_RETRIEVE_SIZE_KEY, 20)
                )
                .user(message)
                .call()
                .content();

        // 3. Trả về đồng thời conversationId và câu trả lời để Client tái sử dụng cho các lượt chat tiếp theo
        return new BookingChatResponse(effectiveConversationId, responseContent);
    }
}
