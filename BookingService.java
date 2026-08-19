package com.example.booking.service;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Service;

@Service
public class BookingService {

    public record RoomCheckRequest(String checkInDate, String checkOutDate, String roomType) {}
    public record RoomCheckResponse(boolean isSuccess, boolean isAvailable, double pricePerNight, String message) {}

    @Tool(description = "Kiểm tra tính trạng còn phòng trống của khách sạn dựa trên ngày nhận phòng (checkInDate), ngày trả phòng (checkOutDate) và loại phòng (roomType). Trả về trạng thái và đơn giá mỗi đêm.")
    public RoomCheckResponse getRoomAvailability(RoomCheckRequest request) {
        if (request == null || request.checkInDate() == null || request.checkOutDate() == null) {
            return new RoomCheckResponse(false, false, 0.0, "Dữ liệu kiểm tra phòng không hợp lệ.");
        }
        String roomType = request.roomType() != null ? request.roomType().trim() : "Standard";
        boolean isAvailable = "Deluxe".equalsIgnoreCase(roomType) || "Standard".equalsIgnoreCase(roomType);
        double price = "Deluxe".equalsIgnoreCase(roomType) ? 1_500_000.0 : 800_000.0;

        return new RoomCheckResponse(true, isAvailable, price, isAvailable ? "Phòng " + roomType + " còn trống." : "Phòng " + roomType + " đã hết.");
    }
}
