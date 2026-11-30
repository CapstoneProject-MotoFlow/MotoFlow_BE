package fu.hl.g64.motorflow.inventory.service.impl;

import fu.hl.g64.motorflow.inventory.repository.StockBalanceRepository;
import fu.hl.g64.motorflow.inventory.service.StockBalanceService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class StockBalanceServiceImpl implements StockBalanceService {

    private final StockBalanceRepository balances;

    @Transactional
    @Override
    public int copySettings(long fromStoreId, long toStoreId, LocalDateTime now) {
        return balances.copySettings(fromStoreId, toStoreId, now);
    }
}
