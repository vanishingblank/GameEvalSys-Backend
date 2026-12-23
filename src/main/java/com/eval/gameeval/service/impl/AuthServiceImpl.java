package com.eval.gameeval.service.impl;

import com.eval.gameeval.mapper.UserMapper;
import com.eval.gameeval.mapper.MenuMapper;
import com.eval.gameeval.models.DTO.User.AdminOnlineUserQueryDTO;
import com.eval.gameeval.models.DTO.User.LoginMetaDTO;
import com.eval.gameeval.models.DTO.User.LoginRequestDTO;
import com.eval.gameeval.models.DTO.User.RefreshRequestDTO;
import com.eval.gameeval.models.VO.AuthProfileVO;
import com.eval.gameeval.models.VO.LoginResponseVO;
import com.eval.gameeval.models.VO.OnlineUserOverviewVO;
import com.eval.gameeval.models.VO.OnlineUserPageVO;
import com.eval.gameeval.models.VO.OnlineUserVO;
import com.eval.gameeval.models.VO.RouteNodeVO;
import com.eval.gameeval.models.VO.RefreshResponseVO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.SessionInfoVO;
import com.eval.gameeval.models.entity.User;
import com.eval.gameeval.models.entity.Menu;
import com.eval.gameeval.models.entity.RoleMenu;
import com.eval.gameeval.security.AuthSessionStore;
import com.eval.gameeval.security.JwtTokenService;
import com.eval.gameeval.service.IAuthService;
import com.eval.gameeval.util.RedisBaseUtil;
import com.eval.gameeval.util.RedisKeyUtil;
import com.eval.gameeval.util.OverviewCacheUtil;
import com.eval.gameeval.util.RedisToken;
import com.eval.gameeval.util.MenuRouteCacheUtil;
import com.eval.gameeval.util.TokenUtil;
import com.eval.gameeval.util.IpLocationService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.io.Serializable;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.stream.Collectors;

@Slf4j
@Service
public class AuthServiceImpl implements IAuthService{

    @Resource
    private UserMapper userMapper;
    @Resource
    private MenuMapper menuMapper;
    @Resource
    private RedisToken redisToken;
    @Resource
    private TokenUtil tokenUtil;
    @Resource
    private JwtTokenService jwtTokenService;
    @Resource
    private AuthSessionStore authSessionStore;
    @Resource
    private MenuRouteCacheUtil menuRouteCacheUtil;
    @Resource
    private RedisBaseUtil redisBaseUtil;
    @Resource
    private PasswordEncoder passwordEncoder;
    @Resource
    private IpLocationService ipLocationService;
    @Resource
    private OverviewCacheUtil overviewCacheUtil;

    @Value("${app.time-zone:Asia/Shanghai}")
    private String appTimeZone;

    private ZoneId appZoneId = ZoneId.systemDefault();

    private static final DateTimeFormatter SESSION_TIME_FORMATTER = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    @PostConstruct
    private void initAppZoneId() {
        try {
            appZoneId = ZoneId.of(appTimeZone);
        } catch (Exception e) {
            appZoneId = ZoneId.systemDefault();
        }
    }
    @Override
    public ResponseVO<LoginResponseVO> login(LoginRequestDTO loginRequest, LoginMetaDTO meta){
        try{
            // 1.查询用户
            User user = userMapper.selectByUsername(loginRequest.getUsername());
            if (user == null){
                return ResponseVO.unauthorized("用户名或密码错误");
            }
            // 账号被禁用或逻辑删除时拒绝登录（与用户名不存在返回相同提示，避免账号枚举）
            if (Boolean.FALSE.equals(user.getIsEnabled()) || Boolean.TRUE.equals(user.getIsDeleted())) {
                return ResponseVO.unauthorized("用户名或密码错误");
            }
            // 2. 验证密码
//            if(Objects.equals(loginRequest.getPassword(), user.getPassword()))
//                {
//                    log.info("用户直接匹配登录成功: userId={}, username={}", user.getId(), user.getUsername());
//                }
//            if (!passwordEncoder.matches(loginRequest.getPassword(), user.getPassword())) {
//                if(Objects.equals(loginRequest.getPassword(), user.getPassword()))
//                {
//                    log.info("用户直接匹配登录成功: userId={}, username={}", user.getId(), user.getUsername());
//                }
//                else{
//                    return ResponseVO.unauthorized("用户名或密码错误");
//                }
//
//            }
            if (!passwordEncoder.matches(loginRequest.getPassword(), user.getPassword())) {
                return ResponseVO.unauthorized("用户名或密码错误");
            }

                // 3. 生成Access/Refresh Token
                String sid = tokenUtil.generateToken();
                String jti = tokenUtil.generateToken();
                String refreshToken = tokenUtil.generateToken();
                String refreshTokenId = tokenUtil.generateToken();

                long tokenVersion = authSessionStore.getTokenVersion(user.getId());
                Map<String, Object> claims = new HashMap<>();
                claims.put("username", user.getUsername());
                claims.put("role", user.getRole());
                claims.put("sid", sid);
                claims.put("type", "access");
                claims.put("tokenVersion", tokenVersion);
                String accessToken = jwtTokenService.generateAccessToken(
                    claims,
                    String.valueOf(user.getId()),
                    jti
                );
                long accessExpEpochSeconds = buildAccessExpEpochSeconds();

                // 4. 保存会话到Redis
                authSessionStore.saveSession(
                    sid,
                    user.getId(),
                    user.getUsername(),
                    user.getRole(),
                    meta != null ? meta.getIp() : null,
                    meta != null ? meta.getDevice() : null,
                    meta != null ? meta.getLoginLocation() : null
                );
                authSessionStore.updateAccessInfo(sid, jti, accessExpEpochSeconds);
                authSessionStore.addUserSession(user.getId(), sid);
                authSessionStore.saveRefresh(sid, refreshToken, refreshTokenId);
                authSessionStore.enforceSessionLimit(user.getId());
                authSessionStore.touchUserOnlineIndex(user.getId());
                clearSessionSummaryCache(user.getId());

                // 5. 构建响应
            LoginResponseVO responseVO = new LoginResponseVO();
                responseVO.setToken(accessToken);
                responseVO.setRefreshToken(refreshToken);
                responseVO.setSid(sid);
                responseVO.setExpireTime(jwtTokenService.getAccessExpireTime());

            LoginResponseVO.UserInfoVO userInfoVO = new LoginResponseVO.UserInfoVO();
            BeanUtils.copyProperties(user, userInfoVO);
            responseVO.setUserInfo(userInfoVO);

            log.info("用户登录成功: userId={}, username={}", user.getId(), user.getUsername());

            return ResponseVO.success("登录成功", responseVO);
        } catch (Exception e){
            log.error("登录错误",e);
            return ResponseVO.error("登录错误");
        }
    }

    @Override
    public ResponseVO<AuthProfileVO> getCurrentUserProfile(Long userId) {
        try {
            User user = getCurrentUser(userId);
            if (user == null) {
                return ResponseVO.unauthorized("未登录或用户不存在");
            }

            List<Menu> accessibleMenus = selectAccessibleMenus(user.getRole());

            AuthProfileVO profileVO = new AuthProfileVO()
                    .setId(user.getId())
                    .setUsername(user.getUsername())
                    .setName(user.getName())
                    .setRole(user.getRole())
                    .setRoles(buildRoles(user.getRole()))
                    .setPermissions(buildPermissions(accessibleMenus));

            return ResponseVO.success("查询成功", profileVO);
        } catch (Exception e) {
            log.error("查询当前用户信息异常", e);
            return ResponseVO.error("查询失败");
        }
    }

    @Override
    public ResponseVO<List<RouteNodeVO>> getCurrentUserRoutes(Long userId) {
        try {
            User user = getCurrentUser(userId);
            if (user == null) {
                return ResponseVO.unauthorized("未登录或用户不存在");
            }

            String roleCode = user.getRole();
            Long menuVersion = menuRouteCacheUtil.getMenuRoutesVersion();
            List<RouteNodeVO> routes = menuRouteCacheUtil.getCachedRoutes(roleCode, menuVersion);
            if (routes == null) {
                List<Menu> accessibleMenus = selectAccessibleMenus(roleCode);
                Map<String, List<String>> menuRoleIndex = buildMenuRoleIndex(menuMapper.selectAllRoleMenus());
                routes = buildRoutes(accessibleMenus, menuRoleIndex);
                menuRouteCacheUtil.cacheRoutes(roleCode, menuVersion, routes);
                log.info("【缓存回填】查询当前用户路由: userId={}, role={}, version={}, count={}",
                        userId, roleCode, menuVersion, routes.size());
            } else {
                log.info("【缓存命中】查询当前用户路由: userId={}, role={}, version={}, count={}",
                        userId, roleCode, menuVersion, routes.size());
            }
            return ResponseVO.success("查询成功", routes);
        } catch (Exception e) {
            log.error("查询当前用户路由异常", e);
            return ResponseVO.error("查询失败");
        }
    }

    @Override
    public ResponseVO<Void> logout(String token) {
        try {
            if (token == null || token.trim().isEmpty()) {
                return ResponseVO.badRequest("Token不能为空");
            }

            // 1. 从Token中获取用户ID
            Long userId = redisToken.getUserIdByToken(token);
            if (userId == null) {
                return ResponseVO.unauthorized("Token无效");
            }

            // 2. 删除Redis中的会话并拉黑当前Access Token
            redisToken.deleteToken(token);
            authSessionStore.rebuildUserOnlineIndex(userId);
            clearSessionSummaryCache(userId);

            log.info("用户退出成功: userId={}", userId);

            return ResponseVO.success("退出成功", null);

        } catch (Exception e) {
            log.error("退出登录异常", e);
            return ResponseVO.error("退出失败");
        }
    }

    @Override
    public ResponseVO<RefreshResponseVO> refresh(RefreshRequestDTO request, String refreshToken) {
        try {
            if (request == null || request.getSid() == null || refreshToken == null || refreshToken.trim().isEmpty()) {
                return ResponseVO.badRequest("参数不能为空");
            }

            String sid = request.getSid();

            if (!authSessionStore.matchRefreshToken(sid, refreshToken)) {
                // 重放/错误 refresh token：撤销该 sid 对应会话并清理用户在线索引
                clearSessionState(sid, resolveSessionUserId(sid));
                return ResponseVO.unauthorized("Refresh Token无效");
            }

            Map<Object, Object> session = authSessionStore.getSession(sid);
            if (session == null || session.isEmpty()) {
                return ResponseVO.unauthorized("会话已失效");
            }

            Long userId = Long.parseLong(session.get("userId").toString());
            // 会话存在不代表账号仍可用：每次刷新都以数据库状态为准。
            User currentUser = userMapper.selectById(userId);
            if (currentUser == null
                    || Boolean.FALSE.equals(currentUser.getIsEnabled())
                    || Boolean.TRUE.equals(currentUser.getIsDeleted())) {
                clearSessionState(sid, userId);
                return ResponseVO.unauthorized("会话已失效");
            }
            String username = currentUser.getUsername();
            String role = currentUser.getRole();

            long currentTokenVersion = authSessionStore.getTokenVersion(userId);
            if (readSessionTokenVersion(session) != currentTokenVersion) {
                // tokenVersion 已变更（如改密/角色变更/强制下线）：旧会话不可继续刷新
                clearSessionState(sid, userId);
                return ResponseVO.unauthorized("会话已失效");
            }

            String jti = tokenUtil.generateToken();
            Map<String, Object> claims = new HashMap<>();
            claims.put("username", username);
            claims.put("role", role);
            claims.put("sid", sid);
            claims.put("type", "access");
            claims.put("tokenVersion", currentTokenVersion);

            String accessToken = jwtTokenService.generateAccessToken(
                    claims,
                    String.valueOf(userId),
                    jti
            );
                long accessExpEpochSeconds = buildAccessExpEpochSeconds();
                // 轮换后旧 access token 立即失效（旧 refresh token 已由 saveRefresh 覆盖）。
                blacklistSessionAccess(session);
                authSessionStore.updateAccessInfo(sid, jti, accessExpEpochSeconds);

            String newRefreshToken = tokenUtil.generateToken();
            String newRefreshTokenId = tokenUtil.generateToken();
            authSessionStore.saveRefresh(sid, newRefreshToken, newRefreshTokenId);
            authSessionStore.refreshSessionTtl(sid);
            authSessionStore.refreshUserSessionsTtl(userId);
            authSessionStore.touchUserOnlineIndex(userId);

            RefreshResponseVO response = new RefreshResponseVO();
            response.setToken(accessToken);
            response.setRefreshToken(newRefreshToken);
            response.setSid(sid);
            response.setExpireTime(jwtTokenService.getAccessExpireTime());

            return ResponseVO.success("刷新成功", response);
        } catch (Exception e) {
            log.error("刷新Token异常", e);
            return ResponseVO.error("刷新失败");
        }
    }

    @Override
    public ResponseVO<List<SessionInfoVO>> getMySessions(Long userId) {
        try {
            if (userId == null) {
                return ResponseVO.unauthorized("未登录");
            }
            Set<String> sids = authSessionStore.getUserSessions(userId);
            List<SessionInfoVO> sessions = buildSessionInfos(sids);

            return ResponseVO.success("查询成功", sessions);
        } catch (Exception e) {
            log.error("查询会话异常", e);
            return ResponseVO.error("查询失败");
        }
    }

    @Override
    public ResponseVO<List<SessionInfoVO>> getUserSessions(Long currentUserId, Long targetUserId) {
        try {
            User currentUser = getCurrentUser(currentUserId);
            if (currentUser == null) {
                return ResponseVO.unauthorized("用户不存在");
            }
            if (!isAdmin(currentUser)) {
                return ResponseVO.forbidden("权限不足");
            }
            User targetUser = userMapper.selectById(targetUserId);
            if (targetUser == null) {
                return ResponseVO.notFound("用户不存在");
            }
            Set<String> sids = authSessionStore.getUserSessions(targetUserId);
            List<SessionInfoVO> sessions = buildSessionInfos(sids);
            return ResponseVO.success("查询成功", sessions);
        } catch (Exception e) {
            log.error("管理员查询会话异常", e);
            return ResponseVO.error("查询失败");
        }
    }

    @Override
    public ResponseVO<Void> kickSession(Long currentUserId, String sid) {
        try {
            User currentUser = getCurrentUser(currentUserId);
            if (currentUser == null) {
                return ResponseVO.unauthorized("用户不存在");
            }
            if (!isAdmin(currentUser)) {
                return ResponseVO.forbidden("权限不足");
            }
            if (sid == null || sid.trim().isEmpty()) {
                return ResponseVO.badRequest("sid不能为空");
            }

            Long targetUserId = authSessionStore.getSessionUserId(sid);
            if (targetUserId == null) {
                return ResponseVO.notFound("会话不存在");
            }

            Map<Object, Object> session = authSessionStore.getSession(sid);
            if (isProtectedSuperAdminSession(currentUser, targetUserId)) {
                return ResponseVO.forbidden("无权操作超级管理员会话");
            }
            blacklistSessionAccess(session);

            authSessionStore.deleteSession(sid);
            authSessionStore.deleteRefresh(sid);
            authSessionStore.removeUserSession(targetUserId, sid);
            authSessionStore.rebuildUserOnlineIndex(targetUserId);
            clearSessionSummaryCache(targetUserId);

            log.info("管理员踢下线: adminId={}, targetUserId={}, sid={}", currentUserId, targetUserId, sid);
            return ResponseVO.success("踢下线成功", null);
        } catch (Exception e) {
            log.error("管理员踢下线异常", e);
            return ResponseVO.error("踢下线失败");
        }
    }

    @Override
    public ResponseVO<Void> kickAllSessions(Long currentUserId, Long targetUserId) {
        try {
            User currentUser = getCurrentUser(currentUserId);
            if (currentUser == null) {
                return ResponseVO.unauthorized("用户不存在");
            }
            if (!isAdmin(currentUser)) {
                return ResponseVO.forbidden("权限不足");
            }
            User targetUser = userMapper.selectById(targetUserId);
            if (targetUser == null) {
                return ResponseVO.notFound("用户不存在");
            }
            if (isProtectedSuperAdminSession(currentUser, targetUserId)) {
                return ResponseVO.forbidden("无权操作超级管理员会话");
            }

            Set<String> sids = authSessionStore.getUserSessions(targetUserId);
            for (String sid : sids) {
                Map<Object, Object> session = authSessionStore.getSession(sid);
                blacklistSessionAccess(session);
                authSessionStore.deleteSession(sid);
                authSessionStore.deleteRefresh(sid);
                authSessionStore.removeUserSession(targetUserId, sid);
            }
            authSessionStore.rebuildUserOnlineIndex(targetUserId);
            clearSessionSummaryCache(targetUserId);

            log.info("管理员踢全端: adminId={}, targetUserId={}", currentUserId, targetUserId);
            return ResponseVO.success("踢下线成功", null);
        } catch (Exception e) {
            log.error("管理员踢全端异常", e);
            return ResponseVO.error("踢下线失败");
        }
    }

    @Override
    public ResponseVO<OnlineUserPageVO> getOnlineUsers(Long currentUserId, AdminOnlineUserQueryDTO query) {
        try {
            User currentUser = getCurrentUser(currentUserId);
            if (currentUser == null) {
                return ResponseVO.unauthorized("用户不存在");
            }
            if (!isAdmin(currentUser)) {
                return ResponseVO.forbidden("权限不足");
            }

            int page = query != null && query.getPage() != null ? query.getPage() : 1;
            int size = query != null && query.getSize() != null ? query.getSize() : 10;
            int offset = (page - 1) * size;

            String role = query != null ? query.getRole() : null;
            String keyWords = query != null ? query.getKeyWords() : null;
            Boolean isEnabled = query != null ? query.getIsEnabled() : null;
            Boolean onlineOnly = query != null ? query.getOnlineOnly() : null;

            boolean onlyOnline = Boolean.TRUE.equals(onlineOnly);
            List<Map<String, Object>> userList;
            Long total;
            if (onlyOnline) {
                Set<Long> onlineUserIds = authSessionStore.getActiveOnlineUserIds();
                if (onlineUserIds.isEmpty()) {
                    OnlineUserPageVO empty = new OnlineUserPageVO();
                    empty.setList(new ArrayList<>());
                    empty.setTotal(0L);
                    empty.setPage(page);
                    empty.setSize(size);
                    return ResponseVO.success("查询成功", empty);
                }
                List<Long> idList = new ArrayList<>(onlineUserIds);
                userList = userMapper.selectPageWithGroupsByIds(idList, role, keyWords, isEnabled, offset, size);
                total = userMapper.countTotalByIds(idList, role, keyWords, isEnabled);
            } else {
                Set<Long> loggedInUserIds = authSessionStore.getLoggedInUserIds();
                if (loggedInUserIds.isEmpty()) {
                    OnlineUserPageVO empty = new OnlineUserPageVO();
                    empty.setList(new ArrayList<>());
                    empty.setTotal(0L);
                    empty.setPage(page);
                    empty.setSize(size);
                    return ResponseVO.success("查询成功", empty);
                }
                List<Long> idList = new ArrayList<>(loggedInUserIds);
                userList = userMapper.selectPageWithGroupsByIds(idList, role, keyWords, isEnabled, offset, size);
                total = userMapper.countTotalByIds(idList, role, keyWords, isEnabled);
            }

            List<OnlineUserVO> onlineUsers = new ArrayList<>();
            for (Map<String, Object> userMap : userList) {
                Long userId = toLong(userMap.get("id"));
                OnlineUserVO vo = new OnlineUserVO();
                vo.setId(userId);
                vo.setUsername((String) userMap.get("username"));
                vo.setName((String) userMap.get("name"));
                vo.setRole((String) userMap.get("role"));
                vo.setIsEnabled(toBoolean(userMap.get("isEnabled")));

                SessionSummary summary = loadSessionSummary(userId);
                vo.setOnlineCount(summary.onlineCount);
                vo.setDevice(summary.device);
                vo.setLoginLocation(summary.loginLocation);
                vo.setIp(summary.ip);
                vo.setLastActiveAt(summary.lastActiveAt);
                vo.setLastLoginAt(summary.lastLoginAt);

                onlineUsers.add(vo);
            }

            OnlineUserPageVO pageVO = new OnlineUserPageVO();
            pageVO.setList(onlineUsers);
            pageVO.setTotal(total);
            pageVO.setPage(page);
            pageVO.setSize(size);

            return ResponseVO.success("查询成功", pageVO);
        } catch (Exception e) {
            log.error("查询在线用户异常", e);
            return ResponseVO.error("查询失败");
        }
    }

    @Override
    public ResponseVO<OnlineUserOverviewVO> getOnlineUsersOverview(Long currentUserId, String role, Boolean isEnabled, Boolean onlineOnly) {
        try {
            User currentUser = getCurrentUser(currentUserId);
            if (currentUser == null) {
                return ResponseVO.unauthorized("用户不存在");
            }
            if (!isAdmin(currentUser)) {
                return ResponseVO.forbidden("权限不足");
            }

            // 无筛选参数时走 Redis 缓存（与其它概览 API 一致）
            boolean hasFilters = role != null || isEnabled != null || onlineOnly != null;
            if (!hasFilters) {
                Object cache = overviewCacheUtil.getOnlineUserOverviewCache();
                if (cache != null) {
                    OnlineUserOverviewVO cachedOverview = (OnlineUserOverviewVO) cache;
                    log.info("【缓存命中】查询在线用户概览: totalUsers={}, onlineUserCount={}",
                            cachedOverview.getTotalUsers(), cachedOverview.getOnlineUserCount());
                    return ResponseVO.success("查询成功", cachedOverview);
                }
            }

            OnlineUserOverviewVO overview = loadOnlineUserOverview(role, isEnabled, onlineOnly);

            // 仅无筛选时写入缓存
            if (!hasFilters) {
                overviewCacheUtil.cacheOnlineUserOverview(overview);
            }

            return ResponseVO.success("查询成功", overview);
        } catch (Exception e) {
            log.error("查询在线用户概览异常", e);
            return ResponseVO.error("查询失败");
        }
    }

    public void warmupOnlineUserOverviewCache() {
        try {
            if (overviewCacheUtil.getOnlineUserOverviewCache() != null) {
                return;
            }

            OnlineUserOverviewVO overview = loadOnlineUserOverview(null, null, null);
            overviewCacheUtil.cacheOnlineUserOverview(overview);

            log.info("全局概览预热完成: key={}, totalUsers={}, onlineUserCount={}",
                    RedisKeyUtil.ONLINE_USER_OVERVIEW_KEY, overview.getTotalUsers(), overview.getOnlineUserCount());
        } catch (Exception e) {
            log.error("全局概览预热异常: key={}", RedisKeyUtil.ONLINE_USER_OVERVIEW_KEY, e);
        }
    }

    private void clearOnlineUserOverviewCache() {
        overviewCacheUtil.clearOnlineUserOverviewCache();
    }

    /**
     * 加载在线用户概览统计（DB + Redis 组合计算）
     */
    private OnlineUserOverviewVO loadOnlineUserOverview(String role, Boolean isEnabled, Boolean onlineOnly) {
        // 1. 确定用户 ID 范围（根据 onlineOnly 参数）
        Set<Long> universeIds = null;
        if (Boolean.TRUE.equals(onlineOnly)) {
            universeIds = authSessionStore.getActiveOnlineUserIds();
        } else if (Boolean.FALSE.equals(onlineOnly)) {
            universeIds = authSessionStore.getLoggedInUserIds();
        }

        List<Long> idList = (universeIds != null && !universeIds.isEmpty())
                ? new ArrayList<>(universeIds)
                : null;

        // 2. 统计 totalUsers（受 role/isEnabled/onlineOnly 影响）
        Long totalUsers;
        if (idList != null) {
            totalUsers = userMapper.countFilteredByIds(idList, role, isEnabled);
        } else {
            totalUsers = userMapper.countFiltered(role, isEnabled);
        }

        // 3. 统计 disabledUserCount（被禁用账号数，按 role 筛选，全量非分页）
        Long disabledUserCount;
        if (idList != null) {
            disabledUserCount = userMapper.countFilteredByIds(idList, role, false);
        } else {
            disabledUserCount = userMapper.countFiltered(role, false);
        }

        // 4. 统计 onlineUserCount 和 activeSessionCount
        Set<Long> activeOnlineIds = authSessionStore.getActiveOnlineUserIds();
        long onlineUserCount = 0L;
        long activeSessionCount = 0L;

        if (!activeOnlineIds.isEmpty()) {
            // 获取 DB 中符合 role + isEnabled 条件的用户 ID 集合
            List<Long> filteredDbIds = userMapper.selectFilteredUserIds(role, isEnabled);
            Set<Long> filteredDbIdSet = new HashSet<>(filteredDbIds);

            // 如果指定了 onlineOnly，再与 universe 做交集
            if (universeIds != null) {
                filteredDbIdSet.retainAll(universeIds);
            }

            // 与活跃在线用户取交集
            Set<Long> onlineIntersection = new HashSet<>(activeOnlineIds);
            onlineIntersection.retainAll(filteredDbIdSet);

            onlineUserCount = (long) onlineIntersection.size();

            // 累加活跃会话数
            for (Long uid : onlineIntersection) {
                SessionSummary summary = loadSessionSummary(uid);
                if (summary != null) {
                    activeSessionCount += Math.max(0, summary.onlineCount);
                }
            }
        }

        return new OnlineUserOverviewVO()
                .setTotalUsers(totalUsers)
                .setOnlineUserCount(onlineUserCount)
                .setActiveSessionCount(activeSessionCount)
                .setDisabledUserCount(disabledUserCount);
    }

    private List<SessionInfoVO> buildSessionInfos(Set<String> sids) {
        if (sids == null || sids.isEmpty()) {
            return List.of();
        }

        Map<String, Map<Object, Object>> sessions = authSessionStore.getSessionsBySids(sids);
        return sids.stream()
                .map(sessions::get)
                .filter(session -> session != null && !session.isEmpty())
                .map(session -> new SessionInfoVO()
                        .setSid(getSessionText(session, "sid"))
                        .setUsername(getSessionText(session, "username"))
                        .setRole(getSessionText(session, "role"))
                        .setIp(getSessionText(session, "ip"))
                        .setDevice(getSessionText(session, "device"))
                        .setLoginLocation(resolveLoginLocation(session))
                        .setLoginAt(formatInstantInAppZone(session.get("loginAt")))
                        .setLastActiveAt(formatInstantInAppZone(session.get("lastActiveAt")))
                        .setStatus(getSessionText(session, "status")))
                .collect(Collectors.toList());
    }

    private User getCurrentUser(Long currentUserId) {
        if (currentUserId == null) {
            return null;
        }
        User user = userMapper.selectById(currentUserId);
        if (user == null || Boolean.FALSE.equals(user.getIsEnabled()) || Boolean.TRUE.equals(user.getIsDeleted())) {
            return null;
        }
        return user;
    }

    private SessionSummary getCachedSessionSummary(Long userId) {
        if (userId == null) {
            return null;
        }
        Object cache = redisBaseUtil.get(RedisKeyUtil.buildOnlineUserSummaryKey(userId));
        if (cache instanceof SessionSummary summary) {
            return summary;
        }
        return null;
    }

    private void cacheSessionSummary(Long userId, SessionSummary summary) {
        if (userId == null || summary == null) {
            return;
        }
        redisBaseUtil.set(RedisKeyUtil.buildOnlineUserSummaryKey(userId), summary, RedisKeyUtil.ONLINE_USER_SUMMARY_TTL);
    }

    private void clearSessionSummaryCache(Long userId) {
        if (userId == null) {
            return;
        }
        redisBaseUtil.delete(RedisKeyUtil.buildOnlineUserSummaryKey(userId));
    }

    private SessionSummary loadSessionSummary(Long userId) {
        if (userId == null) {
            return new SessionSummary(0, null, null, null, null, null);
        }
        SessionSummary cachedSummary = getCachedSessionSummary(userId);
        if (cachedSummary != null) {
            return cachedSummary;
        }

        Set<String> sids = authSessionStore.getUserSessions(userId);
        Map<String, Map<Object, Object>> sessions = authSessionStore.getSessionsBySids(sids);
        int onlineCount = 0;
        Instant latestActive = null;
        Instant latestLogin = null;
        String latestActiveText = null;
        String latestLoginText = null;
        String latestDevice = null;
        String latestLocation = null;
        String latestIp = null;

        for (Map<Object, Object> session : sessions.values()) {
            if (session == null || session.isEmpty()) {
                continue;
            }
            if (authSessionStore.isSessionRecentlyActive(session)) {
                onlineCount++;
            }
            Instant active = parseInstant(session.get("lastActiveAt"));
            if (active != null && (latestActive == null || active.isAfter(latestActive))) {
                latestActive = active;
                latestActiveText = formatInstantInAppZone(session.get("lastActiveAt"));
            }
            Instant login = parseInstant(session.get("loginAt"));
            if (login != null && (latestLogin == null || login.isAfter(latestLogin))) {
                latestLogin = login;
                latestLoginText = formatInstantInAppZone(session.get("loginAt"));
                latestDevice = getSessionText(session, "device");
                latestIp = getSessionText(session, "ip");
                latestLocation = resolveLoginLocation(session);
            }
        }

        SessionSummary summary = new SessionSummary(onlineCount, latestActiveText, latestLoginText, latestDevice, latestLocation, latestIp);
        cacheSessionSummary(userId, summary);
        return summary;
    }

    private Instant parseInstant(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return Instant.parse(value.toString());
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private String formatInstantInAppZone(Object value) {
        if (value == null) {
            return null;
        }
        String raw = value.toString();
        try {
            Instant instant = Instant.parse(raw);
            return SESSION_TIME_FORMATTER.format(instant.atZone(appZoneId));
        } catch (DateTimeParseException e) {
            return raw;
        }
    }

    private String getSessionText(Map<Object, Object> session, String key) {
        if (session == null || key == null) {
            return null;
        }
        Object value = session.get(key);
        return value == null ? null : value.toString();
    }

    private String resolveLoginLocation(Map<Object, Object> session) {
        String location = getSessionText(session, "loginLocation");
        if (location != null && !location.trim().isEmpty()) {
            return location;
        }
        String ip = getSessionText(session, "ip");
        if (ip == null || ip.trim().isEmpty()) {
            return null;
        }
        return ipLocationService.lookup(ip);
    }

    private boolean isAdmin(User user) {
        if (user == null) {
            return false;
        }
        return "super_admin".equals(user.getRole()) || "admin".equals(user.getRole());
    }

    private boolean isProtectedSuperAdminSession(User operator, Long targetUserId) {
        if (operator == null || targetUserId == null) {
            return false;
        }
        if ("super_admin".equals(operator.getRole())) {
            return false;
        }
        User targetUser = userMapper.selectById(targetUserId);
        return targetUser != null && "super_admin".equals(targetUser.getRole());
    }

        private List<String> buildRoles(String role) {
        if (role == null || role.trim().isEmpty()) {
            return List.of();
        }
        return List.of(role);
        }

        private List<String> buildPermissions(List<Menu> menus) {
            if (menus == null || menus.isEmpty()) {
                return List.of();
            }
            return menus.stream()
                    .map(Menu::getMenuCode)
                    .filter(code -> code != null && !code.trim().isEmpty())
                    .map(code -> "menu:" + code + ":view")
                    .distinct()
                    .collect(Collectors.toList());
        }

        private List<Menu> selectAccessibleMenus(String role) {
            if (role == null || role.trim().isEmpty()) {
                return List.of();
            }
            return menuMapper.selectAccessibleMenusByRoleCode(role.trim());
        }

        private List<RouteNodeVO> buildRoutes(List<Menu> menus, Map<String, List<String>> menuRoleIndex) {
            if (menus == null || menus.isEmpty()) {
                return List.of();
            }

            List<Menu> routeMenus = expandRouteMenus(menus);

            Map<Long, RouteNodeVO> nodeMap = new LinkedHashMap<>();
            Map<Long, Menu> menuMap = new LinkedHashMap<>();
            for (Menu menu : routeMenus) {
                if (menu == null || menu.getId() == null) {
                    continue;
                }
                menuMap.put(menu.getId(), menu);
                nodeMap.put(menu.getId(), toRouteNode(menu, menuRoleIndex));
            }

            List<RouteNodeVO> roots = new ArrayList<>();
            for (Menu menu : routeMenus) {
                if (menu == null || menu.getId() == null) {
                    continue;
                }
                RouteNodeVO current = nodeMap.get(menu.getId());
                if (current == null) {
                    continue;
                }
                Long parentId = menu.getParentId();
                if (parentId == null || parentId == 0L || !nodeMap.containsKey(parentId)) {
                    roots.add(current);
                } else {
                    RouteNodeVO parent = nodeMap.get(parentId);
                    if (parent.getChildren() == null) {
                        parent.setChildren(new ArrayList<>());
                    }
                    parent.getChildren().add(current);
                }
            }

            return roots;
        }

        private Map<String, List<String>> buildMenuRoleIndex(List<RoleMenu> roleMenus) {
            if (roleMenus == null || roleMenus.isEmpty()) {
                return Map.of();
            }

            Map<String, LinkedHashSet<String>> index = new LinkedHashMap<>();
            for (RoleMenu roleMenu : roleMenus) {
                if (roleMenu == null) {
                    continue;
                }
                String menuCode = roleMenu.getMenuCode();
                String roleCode = roleMenu.getRoleCode();
                if (menuCode == null || menuCode.trim().isEmpty() || roleCode == null || roleCode.trim().isEmpty()) {
                    continue;
                }
                index.computeIfAbsent(menuCode.trim(), key -> new LinkedHashSet<>()).add(roleCode.trim());
            }

            if (index.isEmpty()) {
                return Map.of();
            }

            Map<String, List<String>> result = new LinkedHashMap<>();
            for (Map.Entry<String, LinkedHashSet<String>> entry : index.entrySet()) {
                result.put(entry.getKey(), new ArrayList<>(entry.getValue()));
            }
            return result;
        }

        private List<Menu> expandRouteMenus(List<Menu> menus) {
            List<Menu> allMenus = menuMapper.selectAllMenus();
            if (allMenus == null || allMenus.isEmpty()) {
                return menus;
            }

            Map<Long, Menu> allMenuMap = new LinkedHashMap<>();
            for (Menu menu : allMenus) {
                if (menu == null || menu.getId() == null) {
                    continue;
                }
                allMenuMap.put(menu.getId(), menu);
            }

            Set<Long> requiredIds = new LinkedHashSet<>();
            for (Menu menu : menus) {
                if (menu == null || menu.getId() == null) {
                    continue;
                }
                collectRouteMenuIds(menu.getId(), allMenuMap, requiredIds);
            }

            if (requiredIds.isEmpty()) {
                return List.of();
            }

            List<Menu> expanded = new ArrayList<>();
            for (Menu menu : allMenus) {
                if (menu == null || menu.getId() == null) {
                    continue;
                }
                if (requiredIds.contains(menu.getId())) {
                    expanded.add(menu);
                }
            }
            return expanded;
        }

        private void collectRouteMenuIds(Long menuId, Map<Long, Menu> allMenuMap, Set<Long> requiredIds) {
            Long currentId = menuId;
            Set<Long> visitedIds = new LinkedHashSet<>();
            while (currentId != null && currentId != 0L && visitedIds.add(currentId)) {
                requiredIds.add(currentId);
                Menu currentMenu = allMenuMap.get(currentId);
                if (currentMenu == null) {
                    return;
                }
                Long parentId = currentMenu.getParentId();
                if (parentId == null || parentId == 0L) {
                    return;
                }
                currentId = parentId;
            }
        }

        private RouteNodeVO toRouteNode(Menu menu, Map<String, List<String>> menuRoleIndex) {
            List<String> roles = menuRoleIndex != null ? menuRoleIndex.get(menu.getMenuCode()) : null;
            return new RouteNodeVO()
                    .setMenuCode(menu.getMenuCode())
                    .setPath(menu.getPath())
                    .setRouteName(menu.getRouteName())
                    .setTitle(menu.getTitle())
                    .setIcon(menu.getIcon())
                    .setHidden(Boolean.TRUE.equals(menu.getHidden()))
                    .setComponentCode(menu.getComponentCode())
                    .setRoles(roles == null ? List.of() : roles)
                    .setPermissionCodes(buildPermissions(List.of(menu)))
                    .setChildren(new ArrayList<>());
        }

    private long buildAccessExpEpochSeconds() {
        return Instant.now().plusSeconds(jwtTokenService.getAccessSeconds()).getEpochSecond();
    }

    /**
     * 清理被撤销/失效的会话，并同步清理用户会话索引与在线统计缓存。
     */
    private void clearSessionState(String sid, Long userId) {
        if (sid != null) {
            authSessionStore.deleteSession(sid);
            authSessionStore.deleteRefresh(sid);
        }
        if (userId != null) {
            authSessionStore.removeUserSession(userId, sid);
            authSessionStore.rebuildUserOnlineIndex(userId);
            clearSessionSummaryCache(userId);
        }
    }

    private Long resolveSessionUserId(String sid) {
        if (sid == null) {
            return null;
        }
        try {
            Map<Object, Object> existing = authSessionStore.getSession(sid);
            if (existing == null || existing.isEmpty() || existing.get("userId") == null) {
                return null;
            }
            return Long.parseLong(existing.get("userId").toString());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private long readSessionTokenVersion(Map<Object, Object> session) {
        if (session == null) {
            return 0L;
        }
        Object raw = session.get("tokenVersion");
        if (raw == null) {
            return 0L;
        }
        if (raw instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(raw.toString());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private void blacklistSessionAccess(Map<Object, Object> session) {
        if (session == null || session.isEmpty()) {
            return;
        }
        Object rawJti = session.get("accessJti");
        String jti = rawJti != null ? rawJti.toString() : null;
        Long exp = toLong(session.get("accessExp"));
        if (jti == null || jti.trim().isEmpty() || exp == null) {
            return;
        }
        long ttlSeconds = exp - Instant.now().getEpochSecond();
        authSessionStore.blacklistAccess(jti, ttlSeconds);
    }

    private Long toLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (Exception e) {
            return null;
        }
    }

    private Boolean toBoolean(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value instanceof Number) {
            return ((Number) value).intValue() != 0;
        }
        if (value instanceof String) {
            String text = ((String) value).trim();
            if ("1".equals(text)) {
                return true;
            }
            if ("0".equals(text)) {
                return false;
            }
            return Boolean.parseBoolean(text);
        }
        return null;
    }

    private static class SessionSummary implements Serializable {
        private static final long serialVersionUID = 1L;
        private int onlineCount;
        private String lastActiveAt;
        private String lastLoginAt;
        private String device;
        private String loginLocation;
        private String ip;

        private SessionSummary() {
        }

        private SessionSummary(int onlineCount, String lastActiveAt, String lastLoginAt, String device, String loginLocation, String ip) {
            this.onlineCount = onlineCount;
            this.lastActiveAt = lastActiveAt;
            this.lastLoginAt = lastLoginAt;
            this.device = device;
            this.loginLocation = loginLocation;
            this.ip = ip;
        }

         public int getOnlineCount() {
             return onlineCount;
         }

         public void setOnlineCount(int onlineCount) {
             this.onlineCount = onlineCount;
         }

         public String getLastActiveAt() {
             return lastActiveAt;
         }

         public void setLastActiveAt(String lastActiveAt) {
             this.lastActiveAt = lastActiveAt;
         }

         public String getLastLoginAt() {
             return lastLoginAt;
         }

         public void setLastLoginAt(String lastLoginAt) {
             this.lastLoginAt = lastLoginAt;
         }
    }
}
