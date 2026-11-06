package com.bank.aird.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpMethod;
import org.springframework.lang.NonNull;
import org.springframework.lang.Nullable;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

import java.io.IOException;

/**
 * 一体化部署（单 Jar / 单镜像）的静态资源与 SPA 路由配置。
 *
 * <p>作用：把打包进 jar 的 {@code classpath:/static/}（构建期由 {@code frontend/dist} 拷贝而来）
 * 作为前端站点根目录对外提供，并实现 <b>SPA history 路由回退</b>：
 * 前端使用 {@code BrowserRouter}（history 模式），直接访问/刷新 {@code /requirements/REQ-2026-001}
 * 这类前端路由时，服务端并不存在对应文件，若直接返回 404 则页面无法刷新。
 * 因此这里用自定义 {@link PathResourceResolver} 在"资源不存在且看起来像前端路由"时回退到
 * {@code index.html}，由前端路由自行渲染。
 *
 * <p>说明：
 * <ul>
 *   <li>不加 {@code @ConditionalOnProperty}：该配置始终生效。后端单独启动（未拷贝 dist）时
 *       {@code classpath:/static/} 可能不存在，此时 resolver 返回 null，表现与改造前一致的 404，
 *       不影响任何 API 行为；</li>
 *   <li>不放行 {@code /api/**} 的兜底：API 路径一律不参与 index.html 回退，避免把接口的 404
 *       伪装成 200 的 HTML；</li>
 *   <li>仅对 {@code GET/HEAD} 生效：写请求（POST/PUT/DELETE）打到未知路径时仍返回 404，语义清晰。</li>
 * </ul>
 */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    /** 前端静态资源根位置（构建期由 frontend/dist 拷贝到 target/classes/static）。 */
    private static final String STATIC_LOCATION = "classpath:/static/";

    /** SPA 入口文件（相对资源根）。 */
    private static final String INDEX_FILE = "index.html";

    /** 不参与 SPA 回退的路径前缀：API、H2 控制台、健康检查等后端自有路径。 */
    private static final String[] NON_SPA_PREFIXES = {"api", "h2-console", "actuator", "error"};

    @Override
    public void addResourceHandlers(@NonNull ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/**")
                .addResourceLocations(STATIC_LOCATION)
                // resourceChain(false)：不启用解析结果缓存，避免开发期替换静态文件后读到旧的 404 缓存；
                // 末尾再挂一个原生 PathResourceResolver 作为兜底（正常情况下由上方的自定义 resolver 处理完）。
                .resourceChain(false)
                .addResolver(new SpaPathResourceResolver())
                .addResolver(new PathResourceResolver());
    }

    /**
     * SPA 感知的资源解析器：先按真实路径查找，找不到再判断是否属于前端路由，是则回退 index.html。
     */
    private static final class SpaPathResourceResolver extends PathResourceResolver {

        @Override
        @Nullable
        protected Resource getResource(@NonNull String resourcePath, @NonNull Resource location) throws IOException {
            // 1) 真实资源优先（/assets/index-xxx.js、/favicon.ico、/index.html 等）
            if (!resourcePath.isEmpty()) {
                Resource resource = location.createRelative(resourcePath);
                if (resource.exists() && resource.isReadable()) {
                    return resource;
                }
            }

            // 2) 不是前端路由请求（API / 带文件后缀 / 非 GET、HEAD / 后端自有路径）→ 不兜底，交给 404
            if (!isSpaRouteRequest(resourcePath)) {
                return null;
            }

            // 3) SPA 回退：返回同目录下的 index.html。
            //    开发期未拷贝 dist 时 static 目录不存在，此处 exists()=false 返回 null，不会 NPE。
            Resource index = location.createRelative(INDEX_FILE);
            if (index.exists() && index.isReadable()) {
                return index;
            }
            return null;
        }

        /**
         * 判断一次静态资源查找是否应当回退到前端入口页。
         *
         * @param resourcePath 已去掉前导斜杠的资源路径（如 ""、"/"、"requirements/1"、"assets/a.js"）
         * @return true 表示按 SPA 路由处理
         */
        private boolean isSpaRouteRequest(@NonNull String resourcePath) {
            // 3.1 只对读请求回退（写请求打到未知路径应是 404，而不是 200 的 HTML）
            if (!isReadOnlyRequest()) {
                return false;
            }
            // 3.2 API / H2 控制台等后端路径不回退
            for (String prefix : NON_SPA_PREFIXES) {
                if (resourcePath.equals(prefix) || resourcePath.startsWith(prefix + "/")) {
                    return false;
                }
            }
            // 3.3 带扩展名的路径视为静态文件请求（缺失就是 404，不能返回 index.html，
            //     否则浏览器会把 HTML 当成 js/css 解析，报 MIME 错误）
            return !resourcePath.contains(".");
        }

        /** 仅 GET/HEAD 视为页面导航请求；取不到请求上下文时按放行处理（不影响资源存在性判断）。 */
        private boolean isReadOnlyRequest() {
            RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
            if (!(attributes instanceof ServletRequestAttributes servletAttributes)) {
                return true;
            }
            HttpServletRequest request = servletAttributes.getRequest();
            String method = request.getMethod();
            return HttpMethod.GET.matches(method) || HttpMethod.HEAD.matches(method);
        }
    }
}
