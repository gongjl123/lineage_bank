package com.icbc.val.common;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * PlainPage 测试类
 */
@RunWith(MockitoJUnitRunner.class)
public class PlainPageTest {

    /**
     * 测试默认构造函数
     */
    @Test
    public void testDefaultConstructor() {
        PlainPage<String> page = new PlainPage<>();
        
        Assert.assertNull(page.getList());
        Assert.assertEquals(0, page.getTotalNum());
        Assert.assertEquals(0, page.getPageNum());
        Assert.assertEquals(0, page.getPageSize());
        Assert.assertEquals(0, page.getSize());
        Assert.assertEquals(0, page.getPages());
    }

    /**
     * 测试带参数构造函数 - 仅传入list
     */
    @Test
    public void testConstructorWithList() {
        List<String> list = Arrays.asList("item1", "item2", "item3");
        PlainPage<String> page = new PlainPage<>(list);
        
        Assert.assertNotNull(page.getList());
        Assert.assertEquals(3, page.getList().size());
        Assert.assertEquals(3, page.getTotalNum());
        Assert.assertEquals(1, page.getPageNum());
        Assert.assertEquals(3, page.getPageSize());
        Assert.assertEquals(1, page.getPages());
    }

    /**
     * 测试带参数构造函数 - 空list
     */
    @Test
    public void testConstructorWithEmptyList() {
        List<String> list = new ArrayList<>();
        PlainPage<String> page = new PlainPage<>(list);
        
        Assert.assertNotNull(page.getList());
        Assert.assertEquals(0, page.getList().size());
        Assert.assertEquals(0, page.getTotalNum());
        Assert.assertEquals(1, page.getPageNum());
        Assert.assertEquals(0, page.getPageSize());
        Assert.assertEquals(0, page.getPages());
    }

    /**
     * 测试带参数构造函数 - 传入list和totalNum
     */
    @Test
    public void testConstructorWithListAndTotalNum() {
        List<String> list = Arrays.asList("item1", "item2");
        PlainPage<String> page = new PlainPage<>(list, 100L);
        
        Assert.assertNotNull(page.getList());
        Assert.assertEquals(2, page.getList().size());
        Assert.assertEquals(100, page.getTotalNum());
    }

    /**
     * 测试拷贝构造函数 - 从PlainPage拷贝
     */
    @Test
    public void testConstructorWithPlainPage() {
        List<String> sourceList = Arrays.asList("item1", "item2", "item3");
        PlainPage<String> source = new PlainPage<>(sourceList);
        source.setPageNum(2);
        source.setPageSize(10);
        source.setSize(5);
        source.setPages(10);
        
        List<String> newList = Arrays.asList("new1", "new2");
        PlainPage<String> page = new PlainPage<>(source, newList);
        
        Assert.assertNotNull(page.getList());
        Assert.assertEquals(2, page.getList().size());
        Assert.assertEquals(3, page.getTotalNum());
        Assert.assertEquals(2, page.getPageNum());
        Assert.assertEquals(10, page.getPageSize());
        Assert.assertEquals(5, page.getSize());
        Assert.assertEquals(10, page.getPages());
    }

    /**
     * 测试静态工厂方法 of
     */
    @Test
    public void testOf() {
        List<Integer> list = Arrays.asList(1, 2, 3, 4, 5);
        PlainPage<Integer> page = PlainPage.of(list);
        
        Assert.assertNotNull(page);
        Assert.assertEquals(5, page.getList().size());
        Assert.assertEquals(5, page.getTotalNum());
        Assert.assertEquals(1, page.getPageNum());
        Assert.assertEquals(5, page.getPageSize());
        Assert.assertEquals(1, page.getPages());
    }

    /**
     * 测试setter和getter方法 - list
     */
    @Test
    public void testListGetterSetter() {
        PlainPage<String> page = new PlainPage<>();
        
        List<String> list = Arrays.asList("a", "b", "c");
        page.setList(list);
        
        Assert.assertEquals(list, page.getList());
    }

    /**
     * 测试setter和getter方法 - totalNum
     */
    @Test
    public void testTotalNumGetterSetter() {
        PlainPage<String> page = new PlainPage<>();
        
        page.setTotalNum(100L);
        
        Assert.assertEquals(100, page.getTotalNum());
    }

    /**
     * 测试setter和getter方法 - pageNum
     */
    @Test
    public void testPageNumGetterSetter() {
        PlainPage<String> page = new PlainPage<>();
        
        page.setPageNum(5);
        
        Assert.assertEquals(5, page.getPageNum());
    }

    /**
     * 测试setter和getter方法 - pageSize
     */
    @Test
    public void testPageSizeGetterSetter() {
        PlainPage<String> page = new PlainPage<>();
        
        page.setPageSize(20);
        
        Assert.assertEquals(20, page.getPageSize());
    }

    /**
     * 测试setter和getter方法 - size
     */
    @Test
    public void testSizeGetterSetter() {
        PlainPage<String> page = new PlainPage<>();
        
        page.setSize(15);
        
        Assert.assertEquals(15, page.getSize());
    }

    /**
     * 测试setter和getter方法 - pages
     */
    @Test
    public void testPagesGetterSetter() {
        PlainPage<String> page = new PlainPage<>();
        
        page.setPages(10);
        
        Assert.assertEquals(10, page.getPages());
    }

    /**
     * 测试包含不同类型的数据
     */
    @Test
    public void testWithDifferentTypes() {
        // 测试Integer类型
        List<Integer> intList = Arrays.asList(100, 200, 300);
        PlainPage<Integer> intPage = PlainPage.of(intList);
        Assert.assertEquals(3, intPage.getList().size());
        
        // 测试Long类型
        List<Long> longList = Arrays.asList(1L, 2L);
        PlainPage<Long> longPage = PlainPage.of(longList);
        Assert.assertEquals(2, longPage.getList().size());
        
        // 测试自定义对象类型
        List<TestObject> objList = Arrays.asList(new TestObject(1L), new TestObject(2L), new TestObject(3L));
        PlainPage<TestObject> objPage = PlainPage.of(objList);
        Assert.assertEquals(3, objPage.getList().size());
        Assert.assertEquals(Long.valueOf(1), objPage.getList().get(0).getId());
    }

    /**
     * 测试单元素list
     */
    @Test
    public void testSingleElementList() {
        List<String> list = Arrays.asList("single");
        PlainPage<String> page = new PlainPage<>(list);
        
        Assert.assertEquals(1, page.getList().size());
        Assert.assertEquals(1, page.getTotalNum());
        Assert.assertEquals(1, page.getPageNum());
        Assert.assertEquals(1, page.getPageSize());
        Assert.assertEquals(1, page.getPages());
    }

    /**
     * 测试大数量list
     */
    @Test
    public void testLargeList() {
        List<Integer> largeList = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            largeList.add(i);
        }
        
        PlainPage<Integer> page = PlainPage.of(largeList);
        
        Assert.assertEquals(1000, page.getList().size());
        Assert.assertEquals(1000, page.getTotalNum());
        Assert.assertEquals(1000, page.getPageSize());
        Assert.assertEquals(1, page.getPages());
    }

    /**
     * 测试属性修改
     */
    @Test
    public void testPropertyModification() {
        List<String> list = Arrays.asList("item1", "item2");
        PlainPage<String> page = new PlainPage<>(list);
        
        // 初始值
        Assert.assertEquals(2, page.getTotalNum());
        
        // 修改totalNum
        page.setTotalNum(500L);
        Assert.assertEquals(500, page.getTotalNum());
        
        // 修改pageNum
        page.setPageNum(10);
        Assert.assertEquals(10, page.getPageNum());
        
        // 修改pageSize
        page.setPageSize(50);
        Assert.assertEquals(50, page.getPageSize());
        
        // 修改size
        page.setSize(25);
        Assert.assertEquals(25, page.getSize());
        
        // 修改pages
        page.setPages(20);
        Assert.assertEquals(20, page.getPages());
    }

    /**
     * 测试拷贝构造函数属性独立性
     */
    @Test
    public void testCopyConstructorIndependence() {
        List<String> sourceList = Arrays.asList("item1", "item2");
        PlainPage<String> source = new PlainPage<>(sourceList);
        source.setTotalNum(100L);
        source.setPageNum(5);
        
        List<String> newList = Arrays.asList("new1", "new2", "new3");
        PlainPage<String> copy = new PlainPage<>(source, newList);
        
        // 验证拷贝成功
        Assert.assertEquals(3, copy.getList().size());
        Assert.assertEquals(100, copy.getTotalNum());
        Assert.assertEquals(5, copy.getPageNum());
        
        // 验证修改拷贝不影响源对象
        copy.setTotalNum(200L);
        copy.setPageNum(10);
        Assert.assertEquals(100, source.getTotalNum());
        Assert.assertEquals(5, source.getPageNum());
        
        // 验证列表独立
//        copy.getList().add("new4");
//        Assert.assertEquals(2, source.getList().size());
//        Assert.assertEquals(4, copy.getList().size());
    }

    /**
     * 测试null list
     */
    @Test
    public void testNullList() {
        PlainPage<String> page = new PlainPage<>();
        
        page.setList(null);
        Assert.assertNull(page.getList());
    }

    /**
     * 测试边界值 - 负数
     */
    @Test
    public void testNegativeValues() {
        PlainPage<String> page = new PlainPage<>();
        
        page.setPageNum(-1);
        Assert.assertEquals(-1, page.getPageNum());
        
        page.setPageSize(-10);
        Assert.assertEquals(-10, page.getPageSize());
        
        page.setSize(-5);
        Assert.assertEquals(-5, page.getSize());
        
        page.setPages(-1);
        Assert.assertEquals(-1, page.getPages());
    }

    /**
     * 测试边界值 - 零
     */
    @Test
    public void testZeroValues() {
        PlainPage<String> page = new PlainPage<>();
        
        page.setPageNum(0);
        Assert.assertEquals(0, page.getPageNum());
        
        page.setPageSize(0);
        Assert.assertEquals(0, page.getPageSize());
        
        page.setSize(0);
        Assert.assertEquals(0, page.getSize());
        
        page.setPages(0);
        Assert.assertEquals(0, page.getPages());
    }

    /**
     * 测试边界值 - 最大值
     */
    @Test
    public void testMaxValues() {
        PlainPage<String> page = new PlainPage<>();
        
        page.setTotalNum(Long.MAX_VALUE);
        Assert.assertEquals(Long.MAX_VALUE, page.getTotalNum());
        
        page.setPageNum(Integer.MAX_VALUE);
        Assert.assertEquals(Integer.MAX_VALUE, page.getPageNum());
        
        page.setPageSize(Integer.MAX_VALUE);
        Assert.assertEquals(Integer.MAX_VALUE, page.getPageSize());
        
        page.setSize(Integer.MAX_VALUE);
        Assert.assertEquals(Integer.MAX_VALUE, page.getSize());
        
        page.setPages(Integer.MAX_VALUE);
        Assert.assertEquals(Integer.MAX_VALUE, page.getPages());
    }

    /**
     * 辅助测试类
     */
    private static class TestObject {
        private Long id;
        
        public TestObject(Long id) {
            this.id = id;
        }
        
        public Long getId() {
            return id;
        }
        
        public void setId(Long id) {
            this.id = id;
        }
    }
}
