package com.ipl.backend_ipl_auction.persistence.repository;

import com.ipl.backend_ipl_auction.persistence.entity.IplFixtureEntity;
import org.springframework.data.repository.Repository;

import java.util.List;

public interface IplFixtureRepository extends Repository<IplFixtureEntity, Long> {
    List<IplFixtureEntity> findBySeasonAndMatchNumberIn(int season, List<Integer> numbers);
    List<IplFixtureEntity> findBySeasonOrderByStartsAtIstAscMatchNumberAsc(int season);
}
