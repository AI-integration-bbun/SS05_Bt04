# BÀI 4: Tích hợp - Thiết kế ChatMemory bền vững (Persistent Memory) cho Booking Agent

---

## 1. Giải pháp thiết kế và phân tách phiên chat (Session-Safety)

### 1.1. Hạn chế chí tử của `InMemoryChatMemory` trên Production
- **Mất dữ liệu khi khởi động lại (Volatility):** `InMemoryChatMemory` lưu trữ danh sách tin nhắn (`List<Message>`) trên vùng nhớ Heap RAM của JVM. Bất cứ khi nào pod/container bị crash, redeploy hoặc restart, toàn bộ ngữ cảnh hội thoại của khách hàng sẽ biến mất hoàn toàn.
- **Hiện tượng "Mất trí nhớ" trong môi trường phân tán (Multi-Instance Inconsistency):** Khi hệ thống chạy trên nhiều Pods/Nodes sau Load Balancer (Kubernetes Cluster), mỗi request của một người dùng có thể được định tuyến (Round-Robin) tới các container khác nhau. Pod A không thể truy cập bộ nhớ RAM của Pod B, dẫn đến tình trạng AI quên ngay thông tin mà khách hàng vừa cung cấp ở câu nói trước đó.

### 1.2. Giải pháp chuyển dịch sang `JdbcChatMemory` (Centralized Persistent Storage)
- **Tập trung hóa trạng thái (Externalized State):** Thay vì lưu trữ trạng thái tại tầng ứng dụng (Stateful Pod), ta chuyển toàn bộ lịch sử trò chuyện sang cơ sở dữ liệu quan hệ MySQL dùng chung (**Stateless Pod Architecture**).
- **Phân tách phiên chat đa người dùng (Conversation Isolation):** Sử dụng khóa định danh phiên `conversationId` làm phân vùng logic (Logical Partitioning). Mọi tin nhắn (User Message, Assistant Message, Tool Execution Response) đều được gán nhãn `conversation_id` trong database, đảm bảo tuyệt đối không có hiện tượng rò rỉ dữ liệu hoặc nhầm lẫn ngữ cảnh giữa các khách hàng khác nhau.

```mermaid
flowchart TD
    Client[Client / Người dùng] -->|HTTP Request: message + conversationId| LB[Load Balancer]
    
    subgraph K8s Cluster [Kubernetes Scaled Pods]
        LB -->|Request 1| Pod1[Backend Pod 1: Stateless]
        LB -->|Request 2| Pod2[Backend Pod 2: Stateless]
        LB -->|Request 3| Pod3[Backend Pod 3: Stateless]
    end

    subgraph Database Layer [MySQL Database Cluster]
        Pod1 -->|Read/Write History by conversationId| DB[(Centralized MySQL: spring_ai_chat_memory)]
        Pod2 -->|Read/Write History by conversationId| DB
        Pod3 -->|Read/Write History by conversationId| DB
    end
```

---

## 2. Mã nguồn Java cấu hình và Controller hoàn chỉnh

### 2.1. Cấu hình Database Chat Memory (`DatabaseChatMemoryConfig.java`)

```java
package com.example.booking.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.jdbc.JdbcChatMemory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import com.example.booking.service.BookingService;

@Configuration
public class DatabaseChatMemoryConfig {

    /**
     * Khởi tạo Bean ChatMemory bền vững lưu trữ trong MySQL qua JdbcTemplate.
     * Tự động quản lý vòng đời lưu trữ và truy xuất tin nhắn theo conversationId.
     */
    @Bean
    public ChatMemory chatMemory(JdbcTemplate jdbcTemplate) {
        return JdbcChatMemory.create(jdbcTemplate);
    }

    /**
     * Cấu hình ChatClient kết hợp MessageChatMemoryAdvisor và BookingService Tools.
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
```

---

### 2.2. DTO phản hồi hội thoại (`BookingChatResponse.java`)

```java
package com.example.booking.dto;

public record BookingChatResponse(
        String conversationId,
        String replyMessage
) {}
```

---

### 2.3. REST Controller phân tách Session an toàn (`BookingController.java`)

```java
package com.example.booking.controller;

import com.example.booking.dto.BookingChatResponse;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.AbstractChatMemoryAdvisor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.UUID;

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

        // 1. Lập trình phòng thủ Session ID:
        // Nếu Client không truyền conversationId (lượt chat đầu tiên) hoặc truyền chuỗi rỗng/khoảng trắng,
        // hệ thống tự động sinh một mã ngẫu nhiên UUID làm Session ID duy nhất cho phiên chat.
        String effectiveConversationId = (conversationId == null || conversationId.trim().isEmpty())
                ? UUID.randomUUID().toString()
                : conversationId.trim();

        String today = LocalDate.now().toString();

        // 2. Kích hoạt ChatClient với Advisor nhận diện conversationId động
        String responseContent = this.chatClient.prompt()
                .system(s -> s.text(SYSTEM_PROMPT_TEMPLATE).param("currentDate", today))
                .advisors(advisor -> advisor
                        // Gán Session ID vào khóa chuẩn của Spring AI ChatMemory
                        .param(AbstractChatMemoryAdvisor.CHAT_MEMORY_CONVERSATION_ID_KEY, effectiveConversationId)
                        // Giới hạn đọc tối đa 20 lượt tương tác gần nhất để tối ưu Context Window
                        .param(AbstractChatMemoryAdvisor.CHAT_MEMORY_RETRIEVE_SIZE_KEY, 20)
                )
                .user(message)
                .call()
                .content();

        // 3. Trả về đồng thời conversationId và nội dung câu trả lời
        // để Client lưu trữ và gửi kèm cho các lượt chat tiếp theo trong cùng phiên.
        return new BookingChatResponse(effectiveConversationId, responseContent);
    }
}
```

---

## 3. Thuyết minh kiến trúc đồng bộ dữ liệu và Scale-out

### 3.1. Cơ chế hoạt động của `MessageChatMemoryAdvisor` trong chu kỳ Request
1. **Giai đoạn tiền xử lý (Pre-execution - Intercepting):**
   - Khi request đến, Advisor chặn luồng trước khi gửi prompt tới LLM.
   - Dựa trên `effectiveConversationId`, Advisor truy vấn bảng lưu trữ trong MySQL:  
     `SELECT * FROM spring_ai_chat_memory WHERE conversation_id = ? ORDER BY timestamp DESC LIMIT 20`.
   - Lịch sử này được tự động chèn vào danh sách tin nhắn của LLM Prompt, tái tạo hoàn hảo ngữ cảnh cuộc trò chuyện.
2. **Giai đoạn gửi tới LLM & Tool Execution:**
   - LLM nhận được đầy đủ: System Prompt (thời gian thực) + Toàn bộ lịch sử chat cũ + Tin nhắn mới của người dùng.
   - AI hiểu trọn vẹn ngữ cảnh (ví dụ: ở tin nhắn 1 khách nói "Tôi muốn phòng Deluxe", ở tin nhắn 2 khách nói "Tôi muốn đặt 3 ngày từ ngày mai" -> AI tự liên kết được loại phòng Deluxe với thời gian mới).
3. **Giai đoạn hậu xử lý (Post-execution - Persisting):**
   - Sau khi LLM sinh phản hồi thành công (hoặc sau khi Tool thực thi xong), Advisor tự động thực thi lệnh `INSERT` để lưu trữ cặp tin nhắn mới (User Input & AI Output) vào MySQL với khóa `conversation_id`.

---

### 3.2. Vì sao giải pháp giúp hệ thống hoạt động ổn định khi Scale-out?

| Tiêu chí | Sử dụng InMemoryChatMemory | Sử dụng JdbcChatMemory (Giải pháp tối ưu) |
| :--- | :--- | :--- |
| **Tính chất Backend Pod** | **Stateful:** Dính chặt dữ liệu vào bộ nhớ của Pod cụ thể. | **Stateless:** Các Pod hoàn toàn bình đẳng, không lưu trạng thái cục bộ. |
| **Định tuyến Load Balancer** | Bắt buộc phải cấu hình Sticky Sessions (phức tạp, dễ nghẽn tải). | Tự do định tuyến (Round-Robin, Least Connection), tối ưu hóa tài nguyên phần cứng. |
| **Khả năng Scale-out (HPA)** | Mở rộng Pods làm phân mảnh bộ nhớ, tỷ lệ mất ngữ cảnh tăng vọt. | Mở rộng Pods (1 -> 100 Pods) mượt mà, mọi Pod đều truy cập cùng một CSDL tập trung. |
| **Khả năng phục hồi (Resilience)** | Pod crash/restart dẫn đến mất 100% lịch sử người dùng. | Pod restart/rolling update không ảnh hưởng đến dữ liệu lịch sử của khách hàng. |
| **Bảo mật & Phân tách dữ liệu** | Dễ rò rỉ nếu quản lý Map/Set trong RAM không chuẩn. | Phân tách cô lập triệt để theo chỉ mục `conversation_id` trong MySQL. |
