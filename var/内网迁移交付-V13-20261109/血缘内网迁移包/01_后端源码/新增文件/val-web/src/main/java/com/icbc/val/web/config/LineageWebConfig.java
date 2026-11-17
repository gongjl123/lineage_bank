package com.icbc.val.web.config;

import com.icbc.val.web.interceptors.LineageSnapshotReadInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** 仅注册血缘请求拦截器，沿用宿主 MVC 和登录配置。 */
@Configuration
public class LineageWebConfig implements WebMvcConfigurer {
    private final LineageSnapshotReadInterceptor snapshot;

    public LineageWebConfig(LineageSnapshotReadInterceptor snapshot) {
        this.snapshot = snapshot;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 内网 CommonInterceptor 使用默认顺序 0，血缘检查在登录校验之后执行。
        registry.addInterceptor(snapshot).addPathPatterns("/lineage-service/**").order(100);
    }
}
