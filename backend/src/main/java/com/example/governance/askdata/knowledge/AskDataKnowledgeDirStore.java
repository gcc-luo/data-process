package com.example.governance.askdata.knowledge;

import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.DirSortItem;
import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.Directory;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.PreparedStatement;
import java.sql.Types;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Knowledge directory tree store with sibling uniqueness, cycle detection, and delete guards. */
public class AskDataKnowledgeDirStore {

    private static final int MAX_NAME_LEN = 128;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public AskDataKnowledgeDirStore(JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
    }

    public List<Directory> list() {
        return jdbc.query(
                "SELECT id, parent_id, name, sort_order FROM askdata_knowledge_dirs ORDER BY sort_order, id",
                (rs, row) -> new Directory(
                        rs.getLong(1),
                        rs.getObject(2, Long.class),
                        rs.getString(3),
                        rs.getInt(4)));
    }

    public long create(String name, Long parentId, long userId) {
        String clean = validName(name);
        Long created = tx.execute(status -> {
            if (parentId != null && jdbc.queryForList(
                    "SELECT id FROM askdata_knowledge_dirs WHERE id=?", Long.class, parentId).isEmpty()) {
                throw new IllegalArgumentException("父目录不存在");
            }
            ensureNoSiblingDuplicate(parentId, clean, null);
            Integer maxOrder = parentId == null
                    ? jdbc.queryForObject(
                            "SELECT COALESCE(MAX(sort_order), -1) FROM askdata_knowledge_dirs WHERE parent_id IS NULL",
                            Integer.class)
                    : jdbc.queryForObject(
                            "SELECT COALESCE(MAX(sort_order), -1) FROM askdata_knowledge_dirs WHERE parent_id=?",
                            Integer.class,
                            parentId);
            int nextOrder = (maxOrder == null ? -1 : maxOrder) + 1;

            var keyHolder = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO askdata_knowledge_dirs(parent_id, name, sort_order, created_by) VALUES (?,?,?,?)",
                        new String[]{"id"});
                if (parentId == null) {
                    ps.setNull(1, Types.BIGINT);
                } else {
                    ps.setLong(1, parentId);
                }
                ps.setString(2, clean);
                ps.setInt(3, nextOrder);
                ps.setLong(4, userId);
                return ps;
            }, keyHolder);
            Number key = keyHolder.getKey();
            if (key == null) {
                throw new IllegalStateException("生成知识目录ID失败");
            }
            return key.longValue();
        });
        if (created == null) {
            throw new IllegalStateException("创建知识目录失败");
        }
        return created;
    }

    public void rename(long id, String name) {
        String clean = validName(name);
        tx.executeWithoutResult(status -> {
            List<Long> parents = jdbc.query(
                    "SELECT parent_id FROM askdata_knowledge_dirs WHERE id=? FOR UPDATE",
                    (rs, row) -> rs.getObject(1, Long.class),
                    id);
            if (parents.isEmpty()) {
                throw new EmptyResultDataAccessException(1);
            }
            Long parentId = parents.get(0);
            ensureNoSiblingDuplicate(parentId, clean, id);
            jdbc.update(
                    "UPDATE askdata_knowledge_dirs SET name=?, updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    clean,
                    id);
        });
    }

    public void delete(long id) {
        tx.executeWithoutResult(status -> {
            if (jdbc.queryForList("SELECT id FROM askdata_knowledge_dirs WHERE id=? FOR UPDATE", Long.class, id).isEmpty()) {
                throw new EmptyResultDataAccessException(1);
            }
            Integer childDirs = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM askdata_knowledge_dirs WHERE parent_id=?",
                    Integer.class,
                    id);
            Integer childItems = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM askdata_knowledge_items WHERE dir_id=?",
                    Integer.class,
                    id);
            if ((childDirs != null && childDirs > 0) || (childItems != null && childItems > 0)) {
                throw new IllegalStateException("目录包含子目录或知识条目，不能删除");
            }
            jdbc.update("DELETE FROM askdata_knowledge_dirs WHERE id=?", id);
        });
    }

    /** Replaces parent links and sort order across the entire tree; rejects cycles and missing nodes. */
    public void sort(List<DirSortItem> items) {
        if (items == null) {
            throw new IllegalArgumentException("目录排序参数不能为空");
        }
        tx.executeWithoutResult(status -> {
            List<Directory> existing = jdbc.query(
                    "SELECT id, parent_id, name, sort_order FROM askdata_knowledge_dirs FOR UPDATE",
                    (rs, row) -> new Directory(rs.getLong(1), rs.getObject(2, Long.class), rs.getString(3), rs.getInt(4)));
            Map<Long, String> namesById = new HashMap<>();
            for (Directory dir : existing) {
                namesById.put(dir.id(), dir.name());
            }

            Map<Long, DirSortItem> byId = new HashMap<>();
            for (DirSortItem item : items) {
                if (item == null || !namesById.containsKey(item.id()) || byId.put(item.id(), item) != null) {
                    throw new IllegalArgumentException("目录排序参数无效");
                }
            }
            if (!byId.keySet().equals(namesById.keySet())) {
                throw new IllegalArgumentException("目录排序必须覆盖全部目录");
            }

            Map<Long, Set<String>> siblingNamesByParent = new HashMap<>();
            for (DirSortItem item : items) {
                Set<Long> seen = new HashSet<>();
                DirSortItem current = item;
                while (current.parentId() != null) {
                    if (!seen.add(current.id())) {
                        throw new IllegalStateException("目录不能移入自身或子孙目录");
                    }
                    current = byId.get(current.parentId());
                    if (current == null) {
                        throw new IllegalArgumentException("父目录不存在");
                    }
                }
                String lowerName = namesById.get(item.id()).toLowerCase(Locale.ROOT);
                Set<String> siblings = siblingNamesByParent.computeIfAbsent(item.parentId(), k -> new HashSet<>());
                if (!siblings.add(lowerName)) {
                    throw new IllegalStateException("同级目录下已存在同名目录");
                }
            }

            for (DirSortItem item : items) {
                jdbc.update(
                        "UPDATE askdata_knowledge_dirs SET parent_id=?, sort_order=?, updated_at=CURRENT_TIMESTAMP WHERE id=?",
                        item.parentId(),
                        item.sortOrder(),
                        item.id());
            }
        });
    }

    /** Collects the directory ID and all descendant directory IDs. */
    public Set<Long> collectSubtreeIds(long dirId) {
        return collectSubtreeIds(list(), dirId);
    }

    static Set<Long> collectSubtreeIds(List<Directory> allDirs, long dirId) {
        Map<Long, List<Long>> childrenByParent = new HashMap<>();
        for (Directory dir : allDirs) {
            if (dir.parentId() != null) {
                childrenByParent.computeIfAbsent(dir.parentId(), k -> new ArrayList<>()).add(dir.id());
            }
        }
        Set<Long> result = new LinkedHashSet<>();
        var queue = new ArrayDeque<Long>();
        queue.add(dirId);
        while (!queue.isEmpty()) {
            long current = queue.poll();
            if (!result.add(current)) {
                continue;
            }
            List<Long> children = childrenByParent.get(current);
            if (children != null) {
                queue.addAll(children);
            }
        }
        return result;
    }

    private void ensureNoSiblingDuplicate(Long parentId, String cleanName, Long excludeId) {
        String lower = cleanName.toLowerCase(Locale.ROOT);
        Integer count;
        if (parentId == null) {
            if (excludeId == null) {
                count = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM askdata_knowledge_dirs WHERE parent_id IS NULL AND LOWER(name)=?",
                        Integer.class,
                        lower);
            } else {
                count = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM askdata_knowledge_dirs WHERE parent_id IS NULL AND LOWER(name)=? AND id<>?",
                        Integer.class,
                        lower,
                        excludeId);
            }
        } else {
            if (excludeId == null) {
                count = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM askdata_knowledge_dirs WHERE parent_id=? AND LOWER(name)=?",
                        Integer.class,
                        parentId,
                        lower);
            } else {
                count = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM askdata_knowledge_dirs WHERE parent_id=? AND LOWER(name)=? AND id<>?",
                        Integer.class,
                        parentId,
                        lower,
                        excludeId);
            }
        }
        if (count != null && count > 0) {
            throw new IllegalStateException("同级目录下已存在同名目录");
        }
    }

    private static String validName(String name) {
        String clean = name == null ? "" : name.trim();
        if (clean.isEmpty() || clean.length() > MAX_NAME_LEN) {
            throw new IllegalArgumentException("目录名称不能为空且长度不能超过128字符");
        }
        return clean;
    }
}
