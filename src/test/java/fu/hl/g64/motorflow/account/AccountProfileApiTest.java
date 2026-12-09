package fu.hl.g64.motorflow.account;

import com.jayway.jsonpath.JsonPath;
import fu.hl.g64.motorflow.account.entity.UserAccount;
import fu.hl.g64.motorflow.account.entity.enums.PermissionCode;
import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.account.repository.UserAccountRepository;
import fu.hl.g64.motorflow.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.Map;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AccountProfileApiTest extends IntegrationTest {

    private static final String PASSWORD = "User2026pass!";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private UserAccountRepository users;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private JsonMapper jsonMapper;

    private Long centralStoreId;
    private Long branchStoreId;

    @BeforeEach
    void setUp() {
        resetDatabaseAndClock();
        centralStoreId = jdbc.queryForObject(
                "INSERT INTO store (store_name, address, status, is_central, updated_at) "
                        + "VALUES ('Cửa hàng Trung tâm', 'Hà Nội', 'ACTIVE', TRUE, now()) RETURNING id",
                Long.class);
        branchStoreId = jdbc.queryForObject(
                "INSERT INTO store (store_name, address, status, is_central, updated_at) "
                        + "VALUES ('Cửa hàng Chi nhánh', 'Hải Phòng', 'ACTIVE', FALSE, now()) RETURNING id",
                Long.class);
    }

    @Test
    void everySignedInRoleCanReadOwnFullProfileFromAccountsMe() throws Exception {
        UserAccount admin = createUser("admin01", "Quản trị viên", "0900000001", "admin@motoflow.vn",
                Role.ADMIN, null, false);
        UserAccount owner = createUser("owner01", "Chủ chuỗi", "0900000002", "owner@motoflow.vn",
                Role.OWNER, null, false);
        UserAccount centralBm = createUser("bm_central", "QL Kho tổng", "0900000003", null,
                Role.BRANCH_MANAGER, centralStoreId, true);
        UserAccount branchBm = createUser("bm_branch", "QL Chi nhánh", null, "bm2@motoflow.vn",
                Role.BRANCH_MANAGER, branchStoreId, false);
        UserAccount staff = createUser("staff01", "Nhân viên kho", "0900000005", "staff@motoflow.vn",
                Role.STAFF, branchStoreId, false);

        String adminToken = signIn("admin01", PASSWORD);
        String ownerToken = signIn("owner01", PASSWORD);
        String centralBmToken = signIn("bm_central", PASSWORD);
        String branchBmToken = signIn("bm_branch", PASSWORD);
        String staffToken = signIn("staff01", PASSWORD);

        mvc.perform(get("/api/v1/accounts/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(admin.getId()))
                .andExpect(jsonPath("$.username").value("admin01"))
                .andExpect(jsonPath("$.fullName").value("Quản trị viên"))
                .andExpect(jsonPath("$.phone").value("0900000001"))
                .andExpect(jsonPath("$.email").value("admin@motoflow.vn"))
                .andExpect(jsonPath("$.role").value("ADMIN"))
                .andExpect(jsonPath("$.storeId").value(nullValue()))
                .andExpect(jsonPath("$.storeName").value(nullValue()))
                .andExpect(jsonPath("$.central").value(false))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.state").value("ACTIVE"))
                .andExpect(jsonPath("$.permissions", hasSize(0)))
                .andExpect(jsonPath("$.mustChangePassword").value(false))
                .andExpect(jsonPath("$.lastLoginAt").value(notNullValue()))
                .andExpect(jsonPath("$.createdAt").value(notNullValue()))
                .andExpect(jsonPath("$.passwordHash").doesNotExist());

        mvc.perform(get("/api/v1/accounts/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(owner.getId()))
                .andExpect(jsonPath("$.role").value("OWNER"))
                .andExpect(jsonPath("$.phone").value("0900000002"))
                .andExpect(jsonPath("$.email").value("owner@motoflow.vn"))
                .andExpect(jsonPath("$.central").value(false));

        mvc.perform(get("/api/v1/accounts/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + centralBmToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(centralBm.getId()))
                .andExpect(jsonPath("$.role").value("BRANCH_MANAGER"))
                .andExpect(jsonPath("$.storeId").value(centralStoreId))
                .andExpect(jsonPath("$.storeName").value("Cửa hàng Trung tâm"))
                .andExpect(jsonPath("$.central").value(true))
                .andExpect(jsonPath("$.permissions", containsInAnyOrder("CATALOG_EDIT", "RETAIL_PRICE_EDIT")));

        mvc.perform(get("/api/v1/accounts/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + branchBmToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(branchBm.getId()))
                .andExpect(jsonPath("$.storeId").value(branchStoreId))
                .andExpect(jsonPath("$.storeName").value("Cửa hàng Chi nhánh"))
                .andExpect(jsonPath("$.central").value(false));

        mvc.perform(get("/api/v1/accounts/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(staff.getId()))
                .andExpect(jsonPath("$.role").value("STAFF"))
                .andExpect(jsonPath("$.storeId").value(branchStoreId))
                .andExpect(jsonPath("$.storeName").value("Cửa hàng Chi nhánh"))
                .andExpect(jsonPath("$.central").value(false));
    }

    @Test
    void nonAdminStillCannotReadOtherAccountsById() throws Exception {
        UserAccount owner = createUser("owner02", "Chủ chuỗi 2", null, null, Role.OWNER, null, false);
        createUser("bm02", "QL 2", null, null, Role.BRANCH_MANAGER, branchStoreId, false);
        createUser("staff02", "NV 2", null, null, Role.STAFF, branchStoreId, false);

        String ownerToken = signIn("owner02", PASSWORD);
        String bmToken = signIn("bm02", PASSWORD);
        String staffToken = signIn("staff02", PASSWORD);

        mvc.perform(get("/api/v1/accounts/{id}", owner.getId()).header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/accounts/{id}", owner.getId()).header(HttpHeaders.AUTHORIZATION, "Bearer " + bmToken))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/accounts/{id}", owner.getId()).header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void unauthenticatedAndTemporaryPasswordUsersAreBlocked() throws Exception {
        mvc.perform(get("/api/v1/accounts/me"))
                .andExpect(status().isUnauthorized());

        LocalDateTime now = LocalDateTime.now(clock);
        UserAccount tempUser = UserAccount.create("temp01", passwordEncoder.encode(PASSWORD), "Người dùng mới",
                Role.STAFF, branchStoreId, null, now);
        users.save(tempUser);

        String tempToken = signIn("temp01", PASSWORD);
        mvc.perform(get("/api/v1/accounts/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + tempToken))
                .andExpect(status().isForbidden());
    }

    private UserAccount createUser(String username, String fullName, String phone, String email,
                                   Role role, Long storeId, boolean grantManagerPermissions) {
        LocalDateTime now = LocalDateTime.now(clock);
        String hash = passwordEncoder.encode(PASSWORD);
        UserAccount user = UserAccount.create(username, hash, fullName, role, storeId, null, now);
        user.changePassword(hash, now);
        user.updateContactDetails(phone, email, now);
        if (grantManagerPermissions) {
            user.setPermission(PermissionCode.CATALOG_EDIT, true, now);
            user.setPermission(PermissionCode.RETAIL_PRICE_EDIT, true, now);
        }
        return users.save(user);
    }

    private String signIn(String username, String password) throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("username", username, "password", password))))
                .andExpect(status().isOk())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.accessToken");
    }
}
