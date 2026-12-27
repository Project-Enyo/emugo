namespace UnityEngine.EventSystems {
public abstract class UIBehaviour : MonoBehaviour { }
}
namespace UnityEngine.UI {
public class Selectable : EventSystems.UIBehaviour {
  public bool interactable { get => false; set { } }
}
}
