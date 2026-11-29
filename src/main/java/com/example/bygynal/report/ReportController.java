package com.example.bygynal.report;

import com.example.bygynal.auth.AuthService;
import com.example.bygynal.common.Web;
import com.example.bygynal.establishment.Establishments;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * Скачивание отчётов Excel. Отчёт заведения — только сотруднику этого заведения (/seller/**),
 * отчёт сервиса и реестр платежей — только администратору (/admin/**). Период — не длиннее года.
 */
@RestController
public class ReportController {
    static final MediaType XLSX = MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    private static final DateTimeFormatter FILE_DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private final Reports reports;
    private final AuthService auth;
    private final Establishments establishments;
    private final Clock clock;

    public ReportController(Reports reports, AuthService auth, Establishments establishments, Clock clock) {
        this.reports = reports; this.auth = auth; this.establishments = establishments; this.clock = clock;
    }

    /** Период отчёта: по умолчанию последние 30 дней; даты меняются местами, если перепутаны. */
    private record Period(LocalDate from, LocalDate to) {}

    private Period period(LocalDate from, LocalDate to) {
        LocalDate today = LocalDate.now(clock);
        LocalDate start = from == null ? today.minusDays(29) : from, end = to == null ? today : to;
        if (end.isBefore(start)) { LocalDate t = start; start = end; end = t; }
        if (start.plusYears(1).isBefore(end)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Период отчёта — не больше года");
        return new Period(start, end);
    }

    private static ResponseEntity<byte[]> file(String name, Period p, byte[] body) {
        String filename = name + " " + FILE_DATE.format(p.from()) + "-" + FILE_DATE.format(p.to()) + ".xlsx";
        return ResponseEntity.ok().contentType(XLSX)
            .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build().toString())
            .body(body);
    }

    @GetMapping("/seller/report.xlsx")
    ResponseEntity<byte[]> establishment(Authentication a, @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        UUID place = auth.user(Web.userId(a)).establishmentId;
        if (place == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        String name = establishments.find(place).map(e -> e.name()).orElse("Заведение");
        Period p = period(from, to);
        return file("Отчёт " + name, p, reports.establishment(place, name, p.from(), p.to()));
    }

    @GetMapping("/admin/reports/service.xlsx")
    ResponseEntity<byte[]> service(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        Period p = period(from, to);
        return file("Отчёт сервиса BugunAL", p, reports.service(p.from(), p.to()));
    }

    @GetMapping("/admin/reports/payments.xlsx")
    ResponseEntity<byte[]> payments(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        Period p = period(from, to);
        return file("Реестр платежей BugunAL", p, reports.payments(p.from(), p.to()));
    }
}
