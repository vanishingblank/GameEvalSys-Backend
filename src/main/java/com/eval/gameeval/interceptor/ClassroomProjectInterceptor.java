package com.eval.gameeval.interceptor;

import com.eval.gameeval.controller.ProjectController;
import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.mapper.ClassroomPublicationMapper;
import com.eval.gameeval.mapper.ProjectMapper;
import com.eval.gameeval.security.CurrentUserContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import java.util.Map;
import java.util.regex.Pattern;

@Component
@RequiredArgsConstructor
public class ClassroomProjectInterceptor implements HandlerInterceptor {
    private static final Pattern PROJECT_ID = Pattern.compile("[1-9][0-9]{0,18}");

    private final CurrentUserContext currentUser;
    private final ClassroomPublicationMapper publications;
    private final ProjectMapper projects;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod method)
                || !(request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> path)
                || !(path.get("projectId") instanceof String projectId)) {
            return true;
        }
        if (!PROJECT_ID.matcher(projectId).matches()) {
            throw BusinessException.badRequest("项目编号必须为正整数");
        }
        long id;
        try {
            id = Long.parseLong(projectId);
        } catch (NumberFormatException ignored) {
            throw BusinessException.badRequest("项目编号超出范围");
        }
        var access = publications.selectAccess(id);
        if (access == null) return true;

        var userId = currentUser.getCurrentUserId();
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getAuthorities().stream().anyMatch(authority ->
                authority.getAuthority().equals("ROLE_super_admin")
                || (authority.getAuthority().equals("ROLE_admin") && access.teacherId().equals(userId)))) {
            return true;
        }
        if (userId != null && isPersonalScoringRead(method, request)) {
            var scope = projects.selectScoringScope(id, userId);
            if (scope != null && scope.eligible()) return true;
        }
        throw BusinessException.forbidden("无权访问该课堂项目");
    }

    private boolean isPersonalScoringRead(HandlerMethod method, HttpServletRequest request) {
        if (method.getBeanType() != ProjectController.class) return false;
        String management = request.getParameter("management");
        return switch (method.getMethod().getName()) {
            case "getProjectDetail", "getUserProjectRecords" -> true;
            case "getProjectGroups" -> management == null || "false".equalsIgnoreCase(management.strip());
            default -> false;
        };
    }
}
