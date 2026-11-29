package com.example.bygynal.common;

import org.springframework.stereotype.Component;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;

/**
 * Суммы в сомах с разделителями разрядов (ТЗ 5.5.3): «1 250 сом», «199,50 сом».
 * В шаблонах доступен как {@code @money.format(...)}.
 */
@Component("money")
public class Money {
    public static String format(BigDecimal value) {
        if (value == null) return "—";
        DecimalFormatSymbols symbols = new DecimalFormatSymbols(Locale.ROOT);
        symbols.setGroupingSeparator(' ');
        symbols.setDecimalSeparator(',');
        BigDecimal v = value.setScale(2, RoundingMode.HALF_UP);
        String pattern = v.stripTrailingZeros().scale() <= 0 ? "#,##0" : "#,##0.00";
        return new DecimalFormat(pattern, symbols).format(v) + " сом";
    }

    public String of(BigDecimal value) { return format(value); }
}
