package com.eval.gameeval.config;

import com.eval.gameeval.interceptor.ClassroomProjectInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
@RequiredArgsConstructor
public class ClassroomProjectWebConfig implements WebMvcConfigurer {
    private final ClassroomProjectInterceptor classroomProjects;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(classroomProjects).addPathPatterns("/projects/{projectId}", "/projects/{projectId}/**");
    }
}
