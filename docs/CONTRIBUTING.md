# Hướng dẫn phát triển MotoFlow Backend

Tài liệu cho người viết code backend: cấu trúc code, database, quy ước và cách thêm một use case.
Cách chạy project xem [README](../README.md); CI/CD xem [CICD.md](CICD.md).

---

## 1. Cấu trúc code

```
src/main/java/fu/hl/g64/motorflow/
├── MotorFlowApplication.java
├── security/      JWT filter, SecurityConfig, AuthenticatedUser (người đang đăng nhập)
├── common/        error/ (BusinessException, GlobalExceptionHandler), audit/ (AuditLog), config/ (Clock giờ VN, OpenAPI)
├── auth/          đăng nhập, đổi mật khẩu, refresh token
├── account/       tài khoản, cấp lại mật khẩu, quyền của BM
├── home/          trang chủ theo vai trò: thông báo chưa đọc, việc đang chờ
├── store/         cửa hàng (mỗi cửa hàng là một kho, có cờ kho tổng), sao chép cấu hình
├── catalog/       nhóm phụ tùng, dòng xe, phụ tùng, mã OEM, ảnh
├── pricing/       bảng giá, lịch sử giá, ngưỡng chiết khấu, quy tắc giá gợi ý
├── partner/       khách hàng, nhà cung cấp
├── sales/         đơn bán (nháp, cọc, soạn hàng, thu tiền, ghi nợ, hủy, tách đơn), nhu cầu chưa đáp ứng
├── receivable/    công nợ, thu nợ, quyền mua nợ, nợ đầu kỳ
├── receiving/     đơn nhập hàng (DNH), phiếu nhận hàng, kiểm nhận, hàng thừa
├── transfer/      yêu cầu bổ sung hàng, lệnh điều chuyển, nhận hàng điều chuyển, sai lệch điều chuyển
├── discrepancy/   sai lệch với nhà cung cấp: trả hàng, giao bù, miễn giao bù
├── inventory/     tồn kho, lô, biến động kho, kỳ kho, tồn đầu kỳ
├── stockcount/    yêu cầu kiểm kê, phiếu kiểm kê
├── adjustment/    phiếu điều chỉnh kho và tiền
├── operation/     giao việc kho, thông báo, tệp đính kèm
├── document/      chứng từ kho, dữ liệu in phiếu
├── report/        báo cáo bán hàng, lợi nhuận, xuất nhập tồn, xuất dữ liệu kế toán
├── tax/           thuế hộ kinh doanh, hóa đơn điện tử
└── upload/        tải ảnh lên Cloudinary
```

Mỗi feature dùng các package con sau, chỉ tạo package nào thực sự cần:

| Package | Chứa |
|---|---|
| `controller/` | REST controller: nhận request, `@Valid`, phân quyền `@PreAuthorize`, gọi service |
| `service/` | interface `XxxService`: khai báo method nghiệp vụ, Javadoc đặt ở đây. Code ngoài feature chỉ inject interface này |
| `service/impl/` | `XxxServiceImpl`: `@Service`, `@Transactional`, `implements XxxService` |
| `helper/` | class tiện ích hoặc `@Component` phụ trợ trong feature, không phải service nghiệp vụ (ví dụ `StoreScope`, `AccountRules`) |
| `repository/` | `JpaRepository<Entity, Long>` |
| `entity/` | entity JPA; enum đặt trong `entity/enums/` |
| `dto/` | request/response (Java `record`) |
| `config/` | cấu hình riêng của feature |

Test đặt ở cùng tên package trong `src/test/java` (ví dụ `account/AccountAdminApiTest.java`).

Feature nào cũng được dùng repository/service của feature khác (monolith thường, không có ranh giới module).
Ngoại lệ duy nhất: **ghi tồn kho** (`stock_balance`, `stock_movement`) chỉ đi qua service của `inventory/`, không gọi thẳng repository của nó. Nhờ vậy mọi chỗ ghi tồn kho cùng một cách (BR-29, không âm kho).

---

## 2. Database

- Schema theo Report 4, mục 3 (Database Design). Thứ tự bảng và cột trong migration theo đúng Report 4.
- Migration Flyway nằm trong `src/main/resources/db/migration/` (`V1__init_schema.sql` là schema gốc, các file sau chỉ chứa phần thay đổi).
- `spring.jpa.hibernate.ddl-auto=validate`: Hibernate không tự tạo bảng. Entity lệch DB thì ứng dụng không khởi động và test fail, nhờ vậy phát hiện lệch sớm.

**Quy tắc:**
- **Không sửa migration đã có**: Flyway báo checksum sai trên mọi máy đã chạy nó.
- Muốn đổi DB thì làm theo thứ tự:
  1. Sửa Report 4 mục 3.
  2. Viết `V<n+1>__mo_ta.sql` chỉ chứa phần thay đổi. Kiểm tra số `n` mới nhất trên `main` trước khi mở PR để không trùng số với PR khác.
  3. Sửa entity cho khớp.
- Script hỗ trợ trong `scripts/seed/` (dữ liệu demo, lịch sử 3 tháng, kiểm tra khớp tồn kho) và `scripts/repair/`.

---

## 3. Quy ước code

### Entity
Viết theo mẫu `UserAccount`, `Store`:

```java
@Entity
@Table(name = "transfer_order")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TransferOrder {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "source_store_id", nullable = false)
    private Long sourceStoreId;              // FK giữ dạng id, không dùng @ManyToOne
    ...
    public static TransferOrder create(..., LocalDateTime now) { ... }   // tạo mới
    public void dispatch(Long by, LocalDateTime now) { ... }             // đổi trạng thái
}
```

- **Không có setter.** Dữ liệu chỉ đổi qua factory method `create(...)` hoặc method nghiệp vụ (`dispatch`, `cancel`, …). Quy tắc nghiệp vụ (BR-xx) được kiểm ngay trong method đó.
- **FK lưu dạng `Long xxxId`.** Chỉ dùng `@ManyToOne` khi thật sự cần load đối tượng kia.
- **Cột có danh sách giá trị** (CHECK IN) dùng `enum` + `@Enumerated(EnumType.STRING)`, đặt trong `entity/enums/`.
- **Thời gian:** luôn lấy giờ từ bean `Clock` (`LocalDateTime.now(clock)`), không gọi `LocalDateTime.now()` trực tiếp, để test chỉnh được giờ (`MutableClock`). Phải gán `createdAt`/`updatedAt` trong code vì Hibernate ghi cả `null`, `DEFAULT NOW()` của DB không có tác dụng.
- **Bảng chỉ ghi thêm** (`stock_movement`, `permission_history`, `audit_log`, `credit_eligibility_event`): không viết method sửa hay xóa.
- **Tồn kho:** `stock_balance` chỉ thay đổi cùng transaction với các dòng `stock_movement` gây ra thay đổi đó (BR-29). Cập nhật số lượng bằng `UPDATE ... SET available_qty = available_qty - :q` (`@Modifying`) hoặc khóa dòng, để hai người thao tác cùng lúc không ghi đè nhau.

### Service
- Mỗi service gồm interface `XxxService` ở `service/` và class `XxxServiceImpl` ở `service/impl/`.
- Code ngoài service (controller, service khác, test) chỉ inject interface.
- Mỗi use case là một method, `@Transactional` ở Impl, đầu method ghi chú UC (ví dụ `// UC-08`).
- Nhận `AuthenticatedUser` để kiểm tra role, cửa hàng và quyền.
- Thao tác quan trọng thì ghi `AuditLog.record(...)` (xem `AccountServiceImpl`).

### Lỗi và thông báo
- Lỗi nghiệp vụ: `throw new BusinessException(HttpStatus.CONFLICT, "MSG45", username);`.
- Mã `MSGxx` lấy từ bảng System Messages của SRS; nội dung tiếng Việt nằm trong `messages.properties`. Mã mới thì thêm vào đó và báo BA bổ sung SRS.
- Mọi lỗi trả về cùng một dạng `{status, code, message, path, fieldErrors?}` (`GlobalExceptionHandler`). Không để lộ lỗi SQL hay stack trace.

### Controller
- URL dạng `/api/v1/<tài-nguyên>`, ví dụ `/api/v1/transfer-orders/{id}/dispatch`.
- Phân quyền theo role bằng `@PreAuthorize("hasRole('OWNER')")`; phạm vi cửa hàng và quyền được cấp kiểm trong service.
- Ghi `@Tag` / `@Operation` kèm mã UC cho Swagger.
- Request/response dùng `record` trong `dto/`, không trả entity ra ngoài.

### Test
- Test tích hợp kế thừa `support/IntegrationTest` (PostgreSQL nhúng + MockMvc), đầu mỗi test gọi `resetDatabaseAndClock()`.
- Mỗi UC tối thiểu test: luồng chính, từng luồng lỗi có mã MSG, và trường hợp sai role.

---

## 4. Thêm một use case mới

Ví dụ UC-xx "Dispatch Transfer Order":

1. Đọc UC spec và các BR liên quan trong Report 3 (SRS).
2. **Entity:** thêm method nghiệp vụ vào `TransferOrder` (`dispatch(...)`), kiểm trạng thái và BR ngay trong đó.
3. **Repository:** thêm query nếu cần.
4. **Service:** khai báo `dispatch(user, id, request)` trong `TransferOrderService`, cài đặt ở `TransferOrderServiceImpl`: kiểm quyền và cửa hàng, gọi entity, ghi tồn kho qua `inventory/`, ghi audit.
5. **DTO + controller:** `POST /api/v1/transfer-orders/{id}/dispatch`, có `@PreAuthorize`.
6. **Message:** thêm mã MSG mới vào `messages.properties` nếu cần.
7. **Test:** `transfer/TransferOrderApiTest extends IntegrationTest`.
8. Chạy `./mvnw verify` cho xanh rồi mới mở PR vào `main` (cần 1 approval).

---

## 5. Biến môi trường khi deploy

Trên server không dùng profile `dev`, nên phải đặt:

| Biến | Ý nghĩa |
|---|---|
| `SPRING_PROFILES_ACTIVE` | `prod` (tắt Swagger, đọc IP client từ `X-Forwarded-For`) |
| `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | kết nối PostgreSQL |
| `MOTOFLOW_JWT_SECRET` | bắt buộc; khóa ký JWT, base64, tối thiểu 256 bit, **không dùng khóa dev** |
| `MOTOFLOW_CORS_ORIGINS` | các domain frontend, cách nhau bằng dấu phẩy |
| `MOTOFLOW_ADMIN_USERNAME`, `MOTOFLOW_ADMIN_PASSWORD` | Admin đầu tiên, chỉ dùng khi DB chưa có Admin; mật khẩu đúng chính sách (chữ, số, ký tự đặc biệt, 8–50 ký tự) |
| `CLOUDINARY_CLOUD_NAME`, `CLOUDINARY_API_KEY`, `CLOUDINARY_API_SECRET` | Cloudinary cho ảnh phụ tùng và chứng từ; để trống thì chức năng tải tệp tắt (MSG76) |
| `HKD_TAX_CODE` | mã số thuế hộ kinh doanh, in ở bên bán trên phiếu; để trống thì phiếu không có dòng mã số thuế |
