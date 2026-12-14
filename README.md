# MotoFlow – Backend

**MotoFlow** là hệ thống quản lý bán hàng và kho cho chuỗi cửa hàng phụ tùng xe máy **Nga Minh** (3 cửa hàng và 1 kho tổng).
Đây là đồ án tốt nghiệp (capstone) SEP490 nhóm G64, Đại học FPT.

Repo này là **REST API** của hệ thống. Giao diện web nằm ở repo [MotoFlow_FE](https://github.com/CapstoneProject-MotoFlow/MotoFlow_FE).

---

## Bài toán

Trước MotoFlow, cửa hàng quản lý bán hàng, nhập hàng và chuyển hàng giữa các chi nhánh bằng sổ sách và Excel, nên:

- không biết chính xác tồn kho từng cửa hàng tại một thời điểm;
- khó theo dõi hàng sai, thiếu, hỏng khi nhận từ nhà cung cấp hoặc khi điều chuyển nội bộ;
- công nợ khách hàng và giá bán theo từng cửa hàng không thống nhất.

MotoFlow gom các nghiệp vụ đó vào một hệ thống chung, tồn kho được ghi theo lô và theo từng biến động.

## Vai trò người dùng

| Vai trò | Công việc chính |
|---|---|
| **Admin** | Quản lý tài khoản, cấp lại mật khẩu |
| **Owner** (chủ cửa hàng) | Cấu hình cửa hàng, giá bán, phân quyền cho quản lý, duyệt điều chỉnh, xem báo cáo |
| **Branch Manager** (quản lý chi nhánh) | Điều hành một cửa hàng: nhập hàng, điều chuyển, kiểm kê, giao việc kho, xử lý sai lệch |
| **Staff** (nhân viên) | Bán hàng, soạn hàng, kiểm nhận hàng, đếm kiểm kê theo việc được giao |

## Chức năng chính

- **Danh mục:** phụ tùng, nhóm phụ tùng, dòng xe tương thích, mã OEM, ảnh; khách hàng, nhà cung cấp.
- **Giá:** bảng giá theo cửa hàng, lịch sử giá, ngưỡng chiết khấu, quy tắc giá gợi ý.
- **Bán hàng:** đơn bán lẻ và bán buôn, đơn nháp, đặt cọc, soạn hàng, thu tiền (tiền mặt, chuyển khoản), ghi nợ, tách đơn, hủy đơn, in phiếu; nhu cầu chưa đáp ứng.
- **Công nợ:** quyền mua nợ, thu nợ và phân bổ, nợ đầu kỳ.
- **Nhập hàng:** đơn nhập hàng (DNH), phiếu nhận hàng, kiểm nhận có ảnh chứng từ, xử lý hàng thừa, thiếu, sai, hỏng với nhà cung cấp (trả hàng, giao bù).
- **Điều chuyển nội bộ:** yêu cầu bổ sung hàng, lệnh điều chuyển, soạn và nhận hàng, xử lý sai lệch khi nhận.
- **Kho:** tồn kho theo lô (NSX, HSD), biến động kho, kiểm kê, tồn đầu kỳ, kỳ kho, phiếu điều chỉnh.
- **Vận hành:** giao việc kho cho nhân viên, thông báo, trang chủ theo vai trò.
- **Báo cáo và thuế:** doanh thu, lợi nhuận, xuất nhập tồn, xuất dữ liệu kế toán, thuế hộ kinh doanh, hóa đơn điện tử.

Danh sách đầy đủ API xem Swagger khi chạy local (mục *Chạy project*).

## Công nghệ

| Thành phần | Công nghệ |
|---|---|
| Ngôn ngữ, framework | Java 21, Spring Boot 4 (Web MVC, Security, Data JPA, Validation, Actuator, Cache) |
| Xác thực | JWT (access token) + refresh token |
| Database | PostgreSQL 17, migration bằng Flyway |
| Tài liệu API | springdoc-openapi (Swagger UI) |
| Khác | Apache POI (Excel), Cloudinary (ảnh), Lombok |
| Test | JUnit 5, MockMvc, PostgreSQL nhúng (không cần Docker) |
| CI/CD | GitHub Actions → Amazon ECR → AWS Lightsail (Docker, Caddy) |

## Kiến trúc

```
Trình duyệt ──► MotoFlow_FE (React, Cloudflare Pages)
                     │  HTTPS /api/v1/*  (JWT)
                     ▼
              MotoFlow_BE (Spring Boot, Docker trên Lightsail, sau Caddy)
                     │
                     ▼
               PostgreSQL 17
```

Backend là một ứng dụng (monolith), code chia **package theo nghiệp vụ** (`sales`, `receiving`, `transfer`, `inventory`, …) trong `fu.hl.g64.motorflow`.
Mọi thay đổi tồn kho đi qua `inventory/` để tồn kho không âm và luôn khớp với biến động kho.
Chi tiết cấu trúc và quy ước code: [docs/CONTRIBUTING.md](docs/CONTRIBUTING.md).

---

## Chạy project

### Yêu cầu
- JDK 21. Không cần cài Maven (đã có `mvnw`).
- Docker hoặc PostgreSQL: tùy chọn (cách B).

Trên Windows (cmd/PowerShell) dùng `mvnw.cmd` thay cho `./mvnw`.

### Cách A: PostgreSQL nhúng (không cần Docker)

```bash
./mvnw spring-boot:test-run
```

- API chạy ở `http://localhost:8080`, database nhúng ở cổng 5433.
- Dữ liệu giữ trong `.dev-postgres/`; xóa thư mục này để làm lại database từ đầu.

### Cách B: PostgreSQL bằng Docker

```bash
docker compose up -d
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

Bắt buộc có profile (không có profile mặc định, thiếu thì ứng dụng không có khóa JWT). Profile `dev` dùng database `motoflow` ở `localhost:5432`, user và mật khẩu đều là `motoflow`.

### Tài khoản và dữ liệu demo
- Khi database chưa có Admin, ứng dụng tự tạo Admin theo `motoflow.bootstrap.admin.*` trong `application-dev.properties`. Lần đăng nhập đầu sẽ bị buộc đổi mật khẩu.
- Nạp dữ liệu demo Nga Minh (3 cửa hàng, tài khoản mọi vai trò, phụ tùng, tồn kho, nhập hàng, điều chuyển, bán hàng, công nợ):

  ```bash
  psql -h localhost -U root -d motoflow -v ON_ERROR_STOP=1 -f scripts/seed/seed_demo_data.sql
  ```

  Mọi tài khoản demo dùng mật khẩu `Demo@2026`. Chạy lại không làm gì thêm.
- `scripts/seed/seed_history_3_months.sql` (chạy sau seed demo) thêm 3 tháng lịch sử bán, nhập, điều chuyển.
- `scripts/seed/check_stock_consistency.sql` kiểm tra tồn kho, tồn lô và biến động kho khớp nhau (không ra dòng nào là khớp).

### Tài liệu API
Swagger UI: `http://localhost:8080/swagger-ui.html` (tắt ở profile `prod`).
Đăng nhập bằng `POST /api/v1/auth/login`, copy `accessToken` vào nút **Authorize**.
Bộ Postman theo từng iteration nằm trong `postman/`.

### Chạy test

```bash
./mvnw verify
```

Test chạy trên PostgreSQL nhúng; lần đầu Maven tải PostgreSQL về nên hơi lâu.

---

## Triển khai

- PR vào `main`: GitHub Actions build và chạy test.
- Merge vào `main`: build Docker image, đẩy lên Amazon ECR, deploy lên Lightsail, chạy smoke test; image lỗi thì tự quay về image cũ.
- Tag `v*`: deploy lại đúng image của commit đó.

Chi tiết pipeline: [docs/CICD.md](docs/CICD.md). Biến môi trường production: [docs/CONTRIBUTING.md#5-biến-môi-trường-khi-deploy](docs/CONTRIBUTING.md#5-biến-môi-trường-khi-deploy).

---

## Nhóm phát triển (SEP490-G64)

| Thành viên | Vai trò |
|---|---|
| Vũ Xuân Trường | Project Manager |
| Nguyễn Minh Anh | Business Analyst |
| Nguyễn Quang Vinh | Backend, kiến trúc |
| Dương Văn Hoàng Mạnh | Backend, môi trường test, triển khai |
| Hoàng Bảo Linh | Frontend |

Tài liệu dự án (SRS, SDS, kế hoạch, test) do nhóm quản lý riêng, không nằm trong repo này.
