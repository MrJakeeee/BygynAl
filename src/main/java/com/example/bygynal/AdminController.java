package com.example.bygynal;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.Authentication;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import jakarta.validation.Valid;
import java.util.*;
import java.time.Instant;
import org.slf4j.LoggerFactory;

@RestController @RequestMapping("/api/admin")
@Transactional
public class AdminController {
    final AuthService auth; final JdbcTemplate jdbc; final Users users; final Offers offers; final Orders orders; final Refunds refunds;
    public AdminController(AuthService auth,JdbcTemplate jdbc,Users users,Offers offers,Orders orders,Refunds refunds) {
        this.auth=auth;this.jdbc=jdbc;this.users=users;this.offers=offers;this.orders=orders;this.refunds=refunds;
    }
    void audit(Authentication a,String action,UUID target) {audit(a,action,target,null);}
    /** Журнал действий администратора (4.15.7): кто, когда, что сделал и почему. */
    void audit(Authentication a,String action,UUID target,String details) {
        UUID actor=AuthController.id(a);
        jdbc.update("insert into admin_audit (id, actor_id, action, target_id, occurred_at, details) values (?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(),actor,action,target,java.sql.Timestamp.from(Instant.now()),details);
        LoggerFactory.getLogger(getClass()).info("Admin {} action {} target {} {}",actor,action,target,details==null?"":details);
    }
    @GetMapping("/users") Object users(@RequestParam(defaultValue="") String search) {
        // Bounded output; never expose hashes or authentication challenges.
        return jdbc.queryForList("select id, name, email, role, blocked, establishment_id from app_users where lower(email) like ? or lower(name) like ? order by email limit 100", "%"+search.toLowerCase(Locale.ROOT)+"%","%"+search.toLowerCase(Locale.ROOT)+"%");
    }
    @GetMapping("/establishments") Object establishments() { return jdbc.queryForList("select * from establishments order by name limit 100"); }
    @PostMapping("/establishments") Object establishment(Authentication a,@Valid @RequestBody Requests.Establishment r) {
        UUID id=UUID.randomUUID(); jdbc.update("insert into establishments (id,name,address) values (?, ?, ?)",id,r.name().trim(),r.address().trim());
        audit(a,"CREATE_ESTABLISHMENT",id); return Map.of("id",id,"message","Заведение создано");
    }
    @PostMapping("/sellers") Object seller(Authentication a,@Valid @RequestBody Requests.Seller r) {
        String email=AuthService.email(r.email());
        if(users.findByEmail(email).isPresent()) throw new ApiError(409,"Этот e-mail уже используется");
        if(jdbc.queryForObject("select count(*) from establishments where id = ?",Integer.class,r.establishmentId())==0) throw new ApiError(400,"Заведение не найдено");
        String temporary="Aa1!"+UUID.randomUUID();
        UserAccount u=new UserAccount(); u.email=email; u.name=r.name().trim(); u.phone=r.phone();
        u.role="SELLER"; u.establishmentId=r.establishmentId(); u.mustChangePassword=true; u.passwordHash=auth.hashPassword(temporary);
        users.saveAndFlush(u);
        auth.send(email,"Учётная запись сотрудника","Администратор создал вашу учётную запись.\nЛогин: "+email+"\nВременный пароль: "+temporary+"\nПри первом входе обязательно смените пароль.");
        audit(a,"CREATE_SELLER",u.id); return Map.of("id",u.id,"message","Сотрудник создан. Временный пароль отправлен на электронную почту");
    }
    /** 4.15.2: изменение названия и адреса заведения. */
    @PatchMapping("/establishments/{id}") Object updateEstablishment(Authentication a,@PathVariable UUID id,@Valid @RequestBody Requests.Establishment r) {
        if(jdbc.update("update establishments set name = ?, address = ? where id = ?",r.name().trim(),r.address().trim(),id)==0) throw new ApiError(404,"Заведение не найдено");
        audit(a,"UPDATE_ESTABLISHMENT",id,r.name().trim()); return AuthController.message("Сведения сохранены");
    }
    /** 4.3.3: заблокированное заведение скрыто из каталога, его активные предложения снимаются с продажи. */
    @PostMapping("/establishments/{id}/block") Object blockEstablishment(Authentication a,@PathVariable UUID id,@Valid @RequestBody Requests.EstablishmentBlock r) {
        if(r.blocked() && (r.reason()==null || r.reason().isBlank())) throw new ApiError(400,"Укажите причину блокировки");
        if(jdbc.update("update establishments set blocked = ? where id = ?",r.blocked(),id)==0) throw new ApiError(404,"Заведение не найдено");
        int withdrawn=0;
        if(r.blocked()) withdrawn=jdbc.update("update offers set withdrawn = true, withdraw_reason = ? where establishment_id = ? and withdrawn = false",
            "Заведение заблокировано: "+r.reason().trim(),id);
        audit(a,r.blocked()?"BLOCK_ESTABLISHMENT":"UNBLOCK_ESTABLISHMENT",id,r.blocked()?r.reason().trim():null);
        return AuthController.message(r.blocked() ? "Заведение заблокировано. Снято предложений: "+withdrawn+". Оплаченные заказы выдаются как обычно" : "Заведение разблокировано");
    }
    /** 4.15.3: снять любое предложение с указанием причины; оплаченные заказы остаются в силе. */
    @PostMapping("/offers/{id}/withdraw") Object withdrawOffer(Authentication a,@PathVariable UUID id,@Valid @RequestBody Requests.Reason r) {
        offers.withdrawByAdmin(id,r.reason()); audit(a,"WITHDRAW_OFFER",id,r.reason().trim());
        return AuthController.message("Предложение снято с продажи");
    }
    /** 4.4.7: отмена предложения с возвратом денег — администратор может в любое время. */
    @PostMapping("/offers/{id}/cancel") Object cancelOffer(Authentication a,@PathVariable UUID id,@Valid @RequestBody Requests.Reason r) {
        int cancelled=orders.cancelOffer(null,id,"ADMIN",AuthController.id(a),r.reason()); audit(a,"CANCEL_OFFER",id,r.reason().trim());
        return AuthController.message("Предложение отменено. Отменено заказов: "+cancelled);
    }
    /** 4.15.5: ручной возврат денег по заказу с указанием причины. */
    @PostMapping("/orders/{id}/refund") Object refund(Authentication a,@PathVariable UUID id,@Valid @RequestBody Requests.Reason r) {
        refunds.manual(id,r.reason().trim(),AuthController.id(a)); audit(a,"MANUAL_REFUND",id,r.reason().trim());
        return AuthController.message("Возврат отправлен в платёжную службу");
    }
    /** Деньги возвращены вне платёжной службы (например, переводом) после ошибки возврата. */
    @PostMapping("/orders/{id}/refund-manual") Object refundManual(Authentication a,@PathVariable UUID id,@Valid @RequestBody Requests.Reason r) {
        refunds.markRefundedManually(id,r.reason().trim(),AuthController.id(a)); audit(a,"MARK_REFUNDED",id,r.reason().trim());
        return AuthController.message("Возврат отмечен как выполненный");
    }
    @PatchMapping("/users/{id}/block") Object block(Authentication a,@PathVariable UUID id,@Valid @RequestBody Requests.Block r) {
        if(id.equals(AuthController.id(a))) throw new ApiError(400,"Нельзя заблокировать себя");
        UserAccount u=auth.lockedUser(id); u.blocked=r.blocked(); u.sessionVersion++;
        audit(a,r.blocked()?"BLOCK_USER":"UNBLOCK_USER",id); return AuthController.message("Статус обновлён");
    }
}
