package sailpoint.api;
import java.util.Iterator;
import java.util.List;
import sailpoint.object.QueryOptions;
import sailpoint.object.SailPointObject;
import sailpoint.tools.GeneralException;
public interface SailPointContext {
    <T extends SailPointObject> T getObjectById(Class<T> c, String id) throws GeneralException;
    <T extends SailPointObject> T getObjectByName(Class<T> c, String n) throws GeneralException;
    <T extends SailPointObject> List<T> getObjects(Class<T> c, QueryOptions q) throws GeneralException;
    <T extends SailPointObject> int countObjects(Class<T> c, QueryOptions q) throws GeneralException;
    <T extends SailPointObject> Iterator<Object[]> search(Class<T> c, QueryOptions q, String props) throws GeneralException;
    void decache(SailPointObject o) throws GeneralException;
    void decache() throws GeneralException;
}
