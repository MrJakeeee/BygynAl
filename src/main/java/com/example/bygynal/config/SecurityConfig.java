package com.example.bygynal.config;

import com.example.bygynal.auth.Users;

import org.springframework.context.annotation.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.*;
import org.springframework.security.web.context.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.cors.*;
import org.springframework.web.filter.OncePerRequestFilter;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.*;

@Configuration
public class SecurityConfig {
    @Bean PasswordEncoder encoder() { return new BCryptPasswordEncoder(12); }
    @Bean SecurityContextRepository contextRepository() { return new HttpSessionSecurityContextRepository(); }
    @Bean SecurityFilterChain security(HttpSecurity http,Users users,SecurityContextRepository repo) throws Exception {
        return http.cors(c->{}).securityContext(c->c.securityContextRepository(repo))
            // Подтверждения платёжной службы приходят не из браузера: CSRF к ним не применяется, их защищает подпись (ТЗ 5.3.3).
            .csrf(c->c.ignoringRequestMatchers("/api/payments/callback"))
            .authorizeHttpRequests(a->a
                .requestMatchers("/", "/catalog", "/catalog/**", "/offers/**", "/login", "/register", "/forgot", "/assets/**", "/css/**", "/js/**", "/api/auth/**", "/api/catalog", "/api/catalog/**", "/error").permitAll()
                // Страница оплаты учебной платёжной службы и приём её подтверждений.
                .requestMatchers("/pay/**", "/api/payments/callback").permitAll()
                .requestMatchers("/orders", "/orders/**", "/api/orders", "/api/orders/**").hasRole("USER")
                .requestMatchers("/admin", "/admin/**").hasRole("ADMIN")
                .requestMatchers("/seller", "/seller/**").hasRole("SELLER")
                .requestMatchers("/api/admin/**").hasRole("ADMIN")
                .requestMatchers("/api/seller/**").hasRole("SELLER")
                .requestMatchers("/api/buyer/**").hasRole("USER")
                .anyRequest().authenticated())
            // API отвечает JSON, страницы — переходом на вход или страницей ошибки (templates/error.html).
            .exceptionHandling(e->e.authenticationEntryPoint((req,res,ex)->{if(api(req)) json(res,401,"Войдите в систему"); else res.sendRedirect("/login");})
                .accessDeniedHandler((req,res,ex)->{if(api(req)) json(res,403,"Недостаточно прав или неверный CSRF-токен"); else res.sendError(403);}))
            .logout(l->l.logoutUrl("/api/logout").logoutSuccessHandler((req,res,a)->res.setStatus(204)).deleteCookies("JSESSIONID"))
            .addFilterAfter(new OncePerRequestFilter() {
                @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain) throws ServletException,IOException {
                    var auth=SecurityContextHolder.getContext().getAuthentication();
                    if(auth!=null && auth.getPrincipal() instanceof Principal p) {
                        var u=users.findById(p.id()).orElse(null);
                        if(u==null||u.blocked||u.sessionVersion!=p.version()) {
                            if(req.getSession(false)!=null) req.getSession(false).invalidate();
                            SecurityContextHolder.clearContext();
                            if(api(req)) json(res,401,"Сессия завершена. Войдите заново"); else res.sendRedirect("/login");
                            return;
                        }
                        String path=req.getRequestURI();
                        if(u.mustChangePassword && !Set.of("/profile","/api/profile","/api/profile/password","/api/auth/csrf","/api/catalog","/api/catalog/types","/api/logout").contains(path) && !path.startsWith("/api/catalog/") && !path.startsWith("/css/") && !path.startsWith("/js/") && !path.startsWith("/assets/")) {
                            if(!path.startsWith("/api/")){res.sendRedirect("/profile"); return;}
                            json(res,403,"Сначала смените временный пароль"); return;
                        }
                    }
                    chain.doFilter(req,res);
                }
            },SecurityContextHolderFilter.class).build();
    }
    static boolean api(HttpServletRequest req) { return req.getRequestURI().startsWith("/api/"); }
    static void json(HttpServletResponse res,int status,String message) throws IOException {
        res.setStatus(status); res.setContentType("application/json;charset=UTF-8"); res.getWriter().write("{\"message\":\""+message+"\"}");
    }
    @Bean CorsConfigurationSource cors(@Value("${app.frontend-origin}") String origin) {
        CorsConfiguration c=new CorsConfiguration(); c.setAllowedOrigins(List.of(origin)); c.setAllowedMethods(List.of("GET","POST","PUT","PATCH","DELETE","OPTIONS"));
        c.setAllowedHeaders(List.of("Content-Type","X-CSRF-TOKEN")); c.setAllowCredentials(true);
        UrlBasedCorsConfigurationSource source=new UrlBasedCorsConfigurationSource(); source.registerCorsConfiguration("/api/**",c); return source;
    }
    public record Principal(UUID id,int version) implements java.io.Serializable {}
}
