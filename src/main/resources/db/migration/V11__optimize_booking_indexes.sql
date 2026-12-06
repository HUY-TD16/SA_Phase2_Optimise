-- Tối ưu existsConfirmedByShowtimeId (Guard khi Admin hủy suất chiếu)
CREATE INDEX idx_bookings_showtime_confirmed
    ON bookings (showtime_id)
    WHERE status = 'CONFIRMED';

-- Tối ưu phân trang danh sách booking của Admin theo thứ tự mới nhất
CREATE INDEX idx_bookings_created_at_desc
    ON bookings (created_at DESC, id DESC);

-- Tối ưu lọc theo trạng thái kèm phân trang của Admin
CREATE INDEX idx_bookings_status_created_at
    ON bookings (status, created_at DESC, id DESC);
